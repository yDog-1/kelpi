#!/usr/bin/env bash
set -Eeuo pipefail
refuse() { printf 'Refused inner entry: %s\n' "$1" >&2; exit 2; }
[[ $# == 1 && $1 == inner && $$ == 1 && $EUID == 0 ]] || refuse 'requires unprivileged namespace launcher and PID 1'
read -r proc_pid _ </proc/self/stat || refuse 'cannot read procfs'
[[ $proc_pid == 1 ]] || refuse '/proc does not present this shell as PID 1'
for ns in user net pid mnt; do
  parent=parent_$ns
  [[ ${!parent-} =~ ^$ns:\[[0-9]+\]$ ]] || refuse "missing caller $ns namespace ID"
  own_id=$(readlink "/proc/self/ns/$ns") || refuse "cannot read current $ns namespace ID"
  init_id=$(readlink "/proc/1/ns/$ns") || refuse "cannot read PID 1 $ns namespace ID"
  [[ $own_id == "$init_id" && $own_id != "${!parent}" ]] || refuse "$ns namespace not isolated"
done
proc_id=$(stat -Lc '%d:%i' /proc) || refuse 'cannot stat /proc'
tmp_id=$(stat -Lc '%d:%i' /tmp) || refuse 'cannot stat /tmp'
proc_mount=$(findmnt --kernel --uniq -n -M /proc -o FSTYPE,PROPAGATION) || refuse 'cannot inspect /proc mount'
root_propagation=$(findmnt --kernel -R -l -n -M / -o PROPAGATION) || refuse 'cannot inspect mount propagation'
[[ ${parent_proc-} =~ ^[0-9]+:[0-9]+$ && $proc_id != "$parent_proc" && $proc_mount =~ ^proc[[:blank:]]+private$ ]] || refuse 'requires fresh private procfs'
[[ ${parent_tmp-} == "$tmp_id" && $root_propagation != *shared* ]] || refuse 'requires non-shared mounts and the caller /tmp before overlay'

root=$(dirname "$(readlink -f "$0")")
[[ $root == "$HOME" && $root == /tmp/kelpi192-run.* ]] || refuse 'requires dedicated /tmp scratch'
cd "$root"
mount -t tmpfs -o mode=1777,nosuid,nodev w01-private-tmp /tmp
private_tmp=$(findmnt --kernel --uniq -n -M /tmp -o SOURCE,FSTYPE,PROPAGATION)
private_tmp_id=$(stat -Lc '%d:%i' /tmp)
[[ $private_tmp =~ ^w01-private-tmp[[:blank:]]+tmpfs[[:blank:]]+private$ && $private_tmp_id != "$parent_tmp" ]]
mkdir /tmp/work
mount --no-canonicalize --bind . /tmp/work
[[ /tmp/work -ef . ]]
root=/tmp/work
cd "$root"
echo 'Verified private user, net, PID, and mount namespaces, procfs, and /tmp'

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
cleanup() {
  local rc=$? bad=${app_cleanup_failed:-0} p listeners
  trap - EXIT ERR TERM INT
  printf 'PRODUCT %s (stage: %s)\n' "${product:-NOT RUN / NOT VERIFIED}" "${stage:-boundary}"
  if [[ -n ${installed:-} ]]; then timeout 30 "${device[@]}" uninstall jp.ydog.kelpi || bad=1; fi
  if [[ -n ${routed:-} ]]; then timeout 8 "${device[@]}" reverse --remove tcp:22222 || bad=1; fi
  if [[ -n ${fixture_started:-} ]]; then ssh_guest "inbox-lease stop" || bad=1; fi
  if [[ -n ${emupid:-} ]]; then
    if [[ -n ${ready:-} ]]; then timeout 8 "${device[@]}" emu kill || bad=1; fi
    stop_job "$emupid" 25 || bad=1
  fi
  if [[ -n ${vm:-} ]]; then
    if [[ -S $qmp ]]; then python3 vm-quit.py "$qmp" || bad=1; fi
    stop_job "$vm" 30 || bad=1
  fi
  if [[ -n ${adbpid:-} ]]; then stop_job "$adbpid" || bad=1; fi
  for ((i=0; i<25; i++)); do
    remaining=(/proc/[0-9]*)
    (( ${#remaining[@]} == 1 )) && break
    sleep .2
  done
  for p in /proc/[0-9]*; do
    if [[ ${p##*/} != 1 ]]; then
      echo "Remaining namespace process ${p##*/}"
      grep -E '^(Name|State|PPid):' "$p/status" 2>/dev/null || :
      bad=1
    fi
  done
  if listeners=$(ss -Hltn); then
    if [[ -n $listeners ]]; then echo 'Remaining namespace TCP listeners' >&2; bad=1; fi
  else
    echo 'Namespace TCP listener check failed' >&2
    bad=1
  fi
  if (( bad )); then
    echo 'NAMESPACE CLEANUP FAIL: PID 1 exit is the fallback' >&2
    (( rc != 0 )) || rc=1
  else
    echo 'NAMESPACE CLEANUP PASS: no remaining processes or TCP listeners'
  fi
  exit "$rc"
}
trap cleanup EXIT
stage=lease-setup
trap 'exit 124' TERM INT
trap 'echo "Replay failed at line $LINENO (exit $?)" >&2' ERR
ip link set lo up
links=$(ip -o link show)
v4_routes=$(ip -4 route show)
v6_routes=$(ip -6 route show)
[[ $links == '1: lo:'* && $links != *$'\n'* && -z $v4_routes && -z $v6_routes ]]
echo 'Loopback only, no IPv4 or IPv6 routes'
export HOME=$root/home TMPDIR=/tmp/w01-runtime ANDROID_USER_HOME=$root/home/.android ANDROID_AVD_HOME=$root/avd
export ANDROID_HOME=$SDK ANDROID_SDK_ROOT=$SDK ADB_SERVER_SOCKET=tcp:127.0.0.1:20738 ANDROID_ADB_SERVER_PORT=20738
export ADB_USB=0 ADB_MDNS_AUTO_CONNECT=0 ADB_LOCAL_TRANSPORT_MAX_PORT=5691
name=w01private
mkdir -p "$ANDROID_USER_HOME" "$TMPDIR/xchg" "$ANDROID_AVD_HOME/$name.avd"
printf 'avd.ini.encoding=UTF-8\npath=%s/%s.avd\ntarget=android-36\n' "$ANDROID_AVD_HOME" "$name" > "$ANDROID_AVD_HOME/$name.ini"
printf 'AvdId=%s\navd.ini.displayname=%s\nimage.sysdir.1=%s/\nhw.device.name=pixel_2\nhw.cpu.arch=x86_64\nhw.ramSize=2048\nhw.lcd.width=1080\nhw.lcd.height=1920\nhw.lcd.density=420\nhw.gpu.enabled=yes\nhw.gpu.mode=swiftshader_indirect\ndisk.dataPartition.size=3G\n' "$name" "$name" "$IMAGE" > "$ANDROID_AVD_HOME/$name.avd/config.ini"
server=("$ADB" -H 127.0.0.1 -P 20738); device=("${server[@]}" -s emulator-5690)
listeners=$(ss -Hltnp 'sport = :20738')
[[ -z $listeners ]]
"$ADB" --one-device kelpi170-no-usb -L tcp:20738 nodaemon server >adb.log 2>&1 & adbpid=$!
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
transport() { timeout 5 "${server[@]}" devices | awk 'NR>1 && NF {print $1, $2}'; }
devices=$(transport)
[[ -z $devices ]]
"$EMULATOR" -avd "$name" -port 5690 -wipe-data -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -no-metrics > emulator.log 2>&1 & emupid=$!
export USE_TMPDIR=1 NIX_DISK_IMAGE="$root/guest.qcow2" QEMU_OPTS=-nographic SHARED_DIR="$TMPDIR/xchg" QEMU_NET_OPTS= QEMU_KERNEL_PARAMS=
qmp=/tmp/w01-qmp.sock
./vm/bin/run-w01-disposable-vm -qmp "unix:$qmp,server=on,wait=off" > serial.raw 2>&1 </dev/null & vm=$!
for ((i=0;i<200;i++)); do
  kill -0 "$vm"; kill -0 "$emupid"
  if grep -m1 -o 'W01_HOST_KEY ssh-rsa [A-Za-z0-9+/=]*' serial.raw | cut -d' ' -f2- > server.pub &&
     ssh-keygen -lf server.pub >/dev/null 2>&1; then break; fi
  sleep 1
done
ssh-keygen -lf server.pub >/dev/null
qemu_verified=0
for p in /proc/[0-9]*; do
  comm=''; read -r comm < "$p/comm" 2>/dev/null || continue
  [[ $comm == qemu-system-x8* || $comm == .qemu-system-x8* ]] || continue
  grep -azFq "$root/guest.qcow2" "$p/cmdline" || continue
  if [[ $(readlink "$p/ns/net") == "$(readlink /proc/self/ns/net)" && $(readlink "$p/ns/pid") == "$(readlink /proc/self/ns/pid)" && $(readlink "$p/ns/user") != "$parent_user" ]]; then qemu_verified=$((qemu_verified+1)); fi
done
[[ $qemu_verified == 1 ]]
printf '[127.0.0.1]:22222 %s\n' "$(<server.pub)" > known_hosts
sshopt=(-F /dev/null -p 22222 -i "$root/client" -o BatchMode=yes -o IdentitiesOnly=yes -o UserKnownHostsFile="$root/known_hosts" -o GlobalKnownHostsFile=/dev/null -o StrictHostKeyChecking=yes -o ConnectTimeout=10 -o ConnectionAttempts=1 -o HostKeyAlgorithms=rsa-sha2-512,rsa-sha2-256)
ssh_guest() { timeout 120 ssh "${sshopt[@]}" w01@127.0.0.1 "$@"; }
if ! ssh_guest 'set -eu; test "$(id -u)" -ne 0; test "$HOME" = /home/w01; test "$XDG_RUNTIME_DIR" = /run/w01-core; test -z "${HC_SOCKET-}${HC_SESSION-}"; test "$(hc --version)" = "hc 0.1.23"; test "$(herdr-app --version)" = "herdr-app 0.1.21"; test "$(pi --version)" = "1.10.0"; inbox-lease start' > fixture.json; then
  ssh_guest 'for f in ~/.w01-inbox/xvfb.log ~/.w01-inbox/desktop.log; do echo "Guest setup log: ${f##*/}"; tail -n 15 "$f" 2>/dev/null || :; done' || :
  exit 1
fi
fixture_started=1
snapshot() {
  ssh_guest 'inbox-lease snapshot' > "$1.json"
  printf 'Host sample %s: %s\n' "$1" "$(<"$1.json")"
  if [[ $1 != baseline ]]; then cmp baseline.json "$1.json"; fi
}
snapshot baseline
boot=''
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
ready=1
printf 'Android release=%s API=%s build=%s fingerprint=%s\n' \
  "$("${device[@]}" shell getprop ro.build.version.release)" "$api" \
  "$("${device[@]}" shell getprop ro.build.id)" "$("${device[@]}" shell getprop ro.build.fingerprint)"
network_id=$(readlink /proc/self/ns/net)
adb_network_id=$(readlink "/proc/$adbpid/ns/net")
emu_network_id=$(readlink "/proc/$emupid/ns/net")
[[ $adb_network_id == "$network_id" && $emu_network_id == "$network_id" ]]
reverses=$("${device[@]}" reverse --list)
[[ -z $reverses ]]
packages=$("${device[@]}" shell pm list packages -u --user 0 jp.ydog.kelpi | tr -d '\r')
[[ -z $packages ]]
echo 'Dedicated API 36 AVD, sole ADB transport, no prior Kelpi install'
if [[ $MODE == lease-only ]]; then
  snapshot lease-only
  echo 'LEASE PREFLIGHT PASS: no APK supplied or installed'
  exit 0
fi
[[ $MODE == product && -f app-debug.apk ]]
stage=candidate-install
"${device[@]}" reverse --no-rebind tcp:22222 tcp:22222
routed=1
reverses=$("${device[@]}" reverse --list)
[[ $reverses == *' tcp:22222 tcp:22222' && $reverses != *$'\n'* ]]
echo 'One fixed loopback mapping to the guest OpenSSH port; no relay or forced command'
"${device[@]}" install app-debug.apk
installed=1
"${device[@]}" shell input keyevent KEYCODE_WAKEUP
"${device[@]}" shell wm dismiss-keyguard
launch() {
  local response
  response=$("${device[@]}" shell am start -W -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER -n jp.ydog.kelpi/.MainActivity | tr -d '\r')
  printf '%s\n' "$response"
  grep -Fxq 'Status: ok' <<< "$response"
  grep -Fxq 'LaunchState: COLD' <<< "$response"
}
stage=ordinary-first-launch-and-ssh-setup
launch
python3 -EBs drive.py setup
# Guest authorizes only the fresh UI-generated public key; no app files are injected.
ssh-keygen -lf kelpi.pub >/dev/null
ssh_guest 'umask 077; mkdir -p ~/.ssh; tee ~/.ssh/authorized_keys >/dev/null' < kelpi.pub
stage=original-inbox-and-unsent-draft
python3 -EBs drive.py write
snapshot before-exit
stage=normal-pi-exit-same-terminal
ssh_guest 'inbox-lease exit-original'
python3 -EBs drive.py removed
stage=normal-replacement-same-terminal
ssh_guest 'inbox-lease start-replacement' > replacement-before.json
printf 'Host sample replacement-before: %s\n' "$(<replacement-before.json)"
python3 - <<'PY'
import json
from pathlib import Path
old, new = [json.loads(Path(f).read_text())['pi'] for f in ('baseline.json', 'replacement-before.json')]
assert old[1] == new[1], 'Beta control identity or history changed'
for k in ('terminal', 'space', 'rootPid', 'rootTicks'):
    assert old[0][k] == new[0][k], f'Core terminal changed: {k}'
for k in ('foregroundPid', 'pid', 'startTicks', 'sessionId'):
    assert old[0][k] != new[0][k], f'Pi did not change: {k}'
assert old[0]['sha256'] == new[0]['originalSha256'], 'original session history was written'
PY
stage=old-route-and-explicit-replacement-selection
python3 -EBs drive.py replacement
stage=final-host-controls
ssh_guest 'inbox-lease replacement' > replacement-after.json
printf 'Host sample replacement-after: %s\n' "$(<replacement-after.json)"
cmp replacement-before.json replacement-after.json
stage=complete
product='PASS: same-terminal Pi replacement; old route unavailable without composer or Send; refreshed Inbox required explicit tap; replacement composer empty; no session-history writes or model requests'
