#!/usr/bin/env bash

lease_loopback() {
  local links v4_routes v6_routes
  ip link set lo up
  links=$(ip -o link show)
  v4_routes=$(ip -4 route show)
  v6_routes=$(ip -6 route show)
  [[ $links == '1: lo:'* && $links != *$'\n'* && -z $v4_routes && -z $v6_routes ]]
  echo 'Loopback only, no IPv4 or IPv6 routes'
}

lease_android_setup() {
  export HOME=$root/home TMPDIR=/tmp/w01-runtime ANDROID_USER_HOME=$root/home/.android ANDROID_AVD_HOME=$root/avd
  export ANDROID_HOME=$SDK ANDROID_SDK_ROOT=$SDK ADB_SERVER_SOCKET=tcp:127.0.0.1:20738 ANDROID_ADB_SERVER_PORT=20738
  export ADB_USB=0 ADB_MDNS_AUTO_CONNECT=0 ADB_LOCAL_TRANSPORT_MAX_PORT=5691
  name=w01private
  mkdir -p "$ANDROID_USER_HOME" "$TMPDIR/xchg" "$ANDROID_AVD_HOME/$name.avd"
  printf 'avd.ini.encoding=UTF-8\npath=%s/%s.avd\ntarget=android-36\n' "$ANDROID_AVD_HOME" "$name" > "$ANDROID_AVD_HOME/$name.ini"
  printf 'AvdId=%s\navd.ini.displayname=%s\nimage.sysdir.1=%s/\nhw.device.name=pixel_2\nhw.cpu.arch=x86_64\nhw.ramSize=2048\nhw.lcd.width=1080\nhw.lcd.height=1920\nhw.lcd.density=420\nhw.gpu.enabled=yes\nhw.gpu.mode=swiftshader_indirect\ndisk.dataPartition.size=3G\n' "$name" "$name" "$IMAGE" > "$ANDROID_AVD_HOME/$name.avd/config.ini"
  server=("$ADB" -H 127.0.0.1 -P 20738); device=("${server[@]}" -s emulator-5690)
}

transport() { timeout 5 "${server[@]}" devices | awk 'NR>1 && NF {print $1, $2}'; }

lease_start_adb() {
  local listeners i devices
  listeners=$(ss -Hltnp 'sport = :20738')
  [[ -z $listeners ]]
  "$ADB" "$@" -L tcp:20738 nodaemon server >adb.log 2>&1 &
  adbpid=$!
  for ((i=0; i<40; i++)); do
    kill -0 "$adbpid"
    listeners=$(ss -Hltnp 'sport = :20738')
    if [[ $listeners != *$'\n'* && $listeners =~ [[:blank:]]127\.0\.0\.1:20738[[:blank:]] && $listeners == *"pid=$adbpid,"* ]]; then break; fi
    sleep .25
  done
  if [[ $listeners == *$'\n'* || ! $listeners =~ [[:blank:]]127\.0\.0\.1:20738[[:blank:]] || $listeners != *"pid=$adbpid,"* ]]; then
    printf 'ADB ownership check failed: %s\n' "$listeners" >&2
    exit 1
  fi
  echo 'Private loopback ADB listener belongs to the launched server'
  devices=$(transport)
  [[ -z $devices ]]
}

lease_start_vm() {
  "$EMULATOR" -avd "$name" -port 5690 -wipe-data -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -no-metrics > emulator.log 2>&1 &
  emupid=$!
  export USE_TMPDIR=1 NIX_DISK_IMAGE="$root/guest.qcow2" QEMU_OPTS=-nographic SHARED_DIR="$TMPDIR/xchg" QEMU_NET_OPTS= QEMU_KERNEL_PARAMS=
  qmp=/tmp/w01-qmp.sock
  ./vm/bin/run-w01-disposable-vm -qmp "unix:$qmp,server=on,wait=off" > serial.raw 2>&1 </dev/null &
  vm=$!
}

lease_verify_vm() {
  local qemu_verified=0 p comm
  for p in /proc/[0-9]*; do
    comm=''; read -r comm < "$p/comm" 2>/dev/null || continue
    [[ $comm == qemu-system-x8* || $comm == .qemu-system-x8* ]] || continue
    grep -azFq "$root/guest.qcow2" "$p/cmdline" || continue
    if [[ $(readlink "$p/ns/net") == "$(readlink /proc/self/ns/net)" && $(readlink "$p/ns/pid") == "$(readlink /proc/self/ns/pid)" && $(readlink "$p/ns/user") != "$parent_user" ]]; then qemu_verified=$((qemu_verified+1)); fi
  done
  [[ $qemu_verified == 1 ]]
  printf '[127.0.0.1]:22222 %s\n' "$(<server.pub)" > known_hosts
  sshopt=(-F /dev/null -p 22222 -i "$root/client" -o BatchMode=yes -o IdentitiesOnly=yes -o UserKnownHostsFile="$root/known_hosts" -o GlobalKnownHostsFile=/dev/null -o StrictHostKeyChecking=yes -o ConnectTimeout=10 -o ConnectionAttempts=1 -o HostKeyAlgorithms=rsa-sha2-512,rsa-sha2-256)
}

lease_verify_android() {
  local boot='' i devices avd_name android_qemu
  for ((i=0;i<180;i++)); do
    kill -0 "$emupid"
    devices=$(transport)
    case "$devices" in
      ''|'emulator-5690 offline') ;;
      'emulator-5690 device') boot=$(timeout 5 "${device[@]}" shell getprop sys.boot_completed | tr -d '\r'); [[ $boot != 1 ]] || break ;;
      *) echo "Unexpected transports: $devices"; exit 1 ;;
    esac
    sleep 1
  done
  [[ $boot == 1 ]]
  avd_name=$(timeout 5 "${device[@]}" emu avd name | tr -d '\r')
  android_qemu=$("${device[@]}" shell getprop ro.kernel.qemu | tr -d '\r')
  api=$("${device[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
  [[ $avd_name == "$name"$'\nOK' && $android_qemu == 1 && $api == 36 ]]
}

lease_verify_network() {
  local network_id adb_network_id emu_network_id
  network_id=$(readlink /proc/self/ns/net)
  adb_network_id=$(readlink "/proc/$adbpid/ns/net")
  emu_network_id=$(readlink "/proc/$emupid/ns/net")
  [[ $adb_network_id == "$network_id" && $emu_network_id == "$network_id" ]]
}

stop_job() {
  local pid=$1 grace=${2:-0} running i
  for ((i=0; i<=grace+20; i++)); do
    running=$(jobs -pr) || return 1
    if ! grep -Fxq "$pid" <<< "$running"; then
      wait "$pid" 2>/dev/null || :
      return 0
    fi
    if (( i == grace )); then kill -TERM "$pid" 2>/dev/null || :; fi
    sleep .2
  done
  running=$(jobs -pr) || return 1
  if grep -Fxq "$pid" <<< "$running"; then kill -KILL "$pid" 2>/dev/null || :; fi
  return 1
}

lease_cleanup() {
  local failed=0 i p listeners
  local -a remaining
  if [[ -n ${emupid:-} ]]; then
    if [[ -n ${ready:-} ]]; then timeout 8 "${device[@]}" emu kill || failed=1; fi
    stop_job "$emupid" 25 || failed=1
  fi
  if [[ -n ${vm:-} ]]; then
    if [[ -S $qmp ]]; then python3 vm-quit.py "$qmp" || failed=1; fi
    stop_job "$vm" 30 || failed=1
  fi
  if [[ -n ${adbpid:-} ]]; then stop_job "$adbpid" || failed=1; fi
  for ((i=0; i<25; i++)); do
    remaining=(/proc/[0-9]*)
    (( ${#remaining[@]} == 1 )) && break
    sleep .2
  done
  for p in /proc/[0-9]*; do
    if [[ ${p##*/} != 1 ]]; then
      echo "Remaining namespace process ${p##*/}"
      grep -E '^(Name|State|PPid):' "$p/status" 2>/dev/null || :
      failed=1
    fi
  done
  if listeners=$(ss -Hltn); then
    if [[ -n $listeners ]]; then echo 'Remaining namespace TCP listeners' >&2; failed=1; fi
  else
    echo 'Namespace TCP listener check failed' >&2
    failed=1
  fi
  return "$failed"
}

lease_versions() {
  local release build emulator_version core_version
  release=$(timeout 5 "${device[@]}" shell getprop ro.build.version.release | tr -d '\r')
  build=$(timeout 5 "${device[@]}" shell getprop ro.build.id | tr -d '\r')
  emulator_version=$(timeout 5 "$EMULATOR" -version | awk 'NR == 1 {print $4}')
  core_version=$(ssh_guest 'hc --version')
  [[ $release =~ ^[a-zA-Z0-9._-]+$ && $build =~ ^[a-zA-Z0-9._-]+$ ]]
  [[ $emulator_version =~ ^[0-9.]+$ ]]
  [[ $core_version =~ ^hc\ [0-9.]+$ ]]
  printf 'Android release=%s API=%s build=%s\nEmulator %s\nCore %s\n' "$release" "$api" "$build" "$emulator_version" "$core_version"
}
