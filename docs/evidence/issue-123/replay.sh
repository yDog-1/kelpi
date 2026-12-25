#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
ulimit -c 0
if [[ ${1:-} != inner ]]; then
  [[ $# == 1 && $EUID != 0 ]] || { echo 'Run unprivileged: bash replay.sh /path/to/app-debug.apk' >&2; exit 2; }
  mode=${KELPI_REPLAY_MODE:-settled-control}
  case "$mode" in
    settled-control|hidden) ;;
    *) echo 'KELPI_REPLAY_MODE must be settled-control or hidden' >&2; exit 2 ;;
  esac
  : "${W01_NIXPKGS:?}" "${W01_CORE:?}" "${W01_PI:?}" "${W01_PYTHON:?}" "${ANDROID_HOME:?}" "${W01_EMULATOR:?}" "${W01_IMAGE:?}"
  [[ $W01_NIXPKGS == /nix/store/* && $W01_CORE == /nix/store/* && $W01_PI == /nix/store/* && $W01_PYTHON == /nix/store/* ]]
  [[ $("$W01_CORE/bin/hc" --version) == 'hc 0.1.23' ]]
  src=$(dirname "$(readlink -f "$0")")
  sdk=$(realpath "$ANDROID_HOME")
  emulator=$(realpath "$W01_EMULATOR")
  image=$(realpath "$W01_IMAGE")
  apk=$(realpath "$1")
  : "${W01_APK_SHA256:?Set W01_APK_SHA256 to the independently recorded APK digest}"
  expected=$W01_APK_SHA256
  [[ $expected =~ ^[0-9a-f]{64}$ ]]
  scratch_parent=$(realpath "$HOME")
  [[ $scratch_parent != /tmp && $scratch_parent != /tmp/* ]]
  scratch=$(mktemp -d "$scratch_parent/.kelpi-w01-android.XXXXXXXX")
  remove_scratch() {
    local rc=$?
    if rm -rf -- "$scratch" && [[ ! -e $scratch ]]; then
      echo 'SCRATCH CLEANUP PASS: removed owned scratch'
    else
      echo 'SCRATCH CLEANUP FAIL: could not remove owned scratch' >&2
      rc=1
    fi
    exit "$rc"
  }
  trap remove_scratch EXIT
  cd "$scratch"
  cp "$src"/{replay.sh,guest.nix,ui.py,model.py,observe.py,proxy-server.py} .
  cp "$src/../w01/android-core/vm-quit.py" .
  cp "$src/../w01/android-core/ui.py" ui-setup.py
  cp "$src/../../../host/pi/kelpi-bridge.ts" .
  cp "$src/../a03/proxy.py" .
  cp "$apk" app-debug.apk
  printf '%s  app-debug.apk\n' "$expected" | sha256sum --check
  ssh-keygen -q -t ed25519 -N '' -C w01-disposable-provision -f client
  timeout -k 10 240 nix-build --timeout 120 --builders '' --option substitute false \
    --arg nixpkgs "$W01_NIXPKGS" --argstr core "$W01_CORE" --argstr pi "$W01_PI" --argstr python "$W01_PYTHON" guest.nix -o vm
  for ns in user net pid mnt; do
    id=$(readlink "/proc/self/ns/$ns")
    printf -v "parent_$ns" '%s' "$id"
    export "parent_$ns"
  done
  parent_proc=$(stat -Lc '%d:%i' /proc)
  parent_tmp=$(stat -Lc '%d:%i' /tmp)
  timeout -k 20 650 env -i PATH="$PATH" HOME="$PWD" parent_user="$parent_user" parent_net="$parent_net" \
    parent_pid="$parent_pid" parent_mnt="$parent_mnt" parent_proc="$parent_proc" parent_tmp="$parent_tmp" \
    SDK="$sdk" EMULATOR="$emulator" ADB="$sdk/platform-tools/adb" IMAGE="$image" REPLAY_MODE="$mode" \
    unshare -Urmnpf --propagation private --kill-child --mount-proc bash "$PWD/replay.sh" inner
  exit
fi
refuse() { printf 'Refused inner entry: %s\n' "$1" >&2; exit 2; }
[[ $# == 1 && $$ == 1 && $EUID == 0 ]] || refuse 'requires unprivileged namespace launcher and PID 1'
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
[[ $root == "$HOME" && $root != /tmp && $root != /tmp/* && ${root##*/} == .kelpi-w01-android.* ]] || refuse 'requires owned scratch outside /tmp'
cd "$root"
mount -t tmpfs -o mode=1777,nosuid,nodev w01-private-tmp /tmp
private_tmp=$(findmnt --kernel --uniq -n -M /tmp -o SOURCE,FSTYPE,PROPAGATION)
private_tmp_id=$(stat -Lc '%d:%i' /tmp)
[[ $private_tmp =~ ^w01-private-tmp[[:blank:]]+tmpfs[[:blank:]]+private$ && $private_tmp_id != "$parent_tmp" ]]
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
  printf 'PRODUCT %s\n' "${product:-NOT VERIFIED}"
  if (( rc != 0 )) && [[ -n ${scenario_started:-} ]]; then
    echo 'Scenario failure evidence (redacted):' >&2
    python3 ui.py snapshot --address "$address" --reply "$reply" --evidence failure-ui.json >&2 || echo 'UI snapshot unavailable' >&2
    observe >failure-observe.json 2>/dev/null && python3 -c 'import json; d=json.load(open("failure-observe.json")); print("host counts:", {k:d[k] for k in ("prompts", "replies", "receipts")})' >&2 || echo 'Host observation unavailable' >&2
    "${device[@]}" logcat -d -s KelpiConnection:I '*:S' 2>/dev/null | python3 -c 'import re,sys; lines=[m.group() for line in sys.stdin for m in [re.search(r"SSH attempt=[0-9]+ (?:starting phase=[A-Za-z]+|ready(?: connection lost reason=[A-Za-z_]+)?|cancelled|failed reason=[A-Za-z_]+ retry=[A-Za-z]+)", line)] if m]; print("recent connection events:", lines[-12:])' >&2 || :
  elif (( rc != 0 )); then
    echo 'SETUP FAILED: scenario was not reached' >&2
    if [[ -n ${connect_attempted:-} ]]; then setup_evidence >&2; fi
  fi
  if (( rc != 0 )) && [[ -n ${emupid:-} && -z ${ready:-} && -f emulator.log ]]; then
    echo 'Emulator startup diagnostics:' >&2
    grep -E '^(ERROR|FATAL|PANIC)' emulator.log | tail -n 20 >&2 || :
    if [[ -f serial.raw ]]; then grep -E '(No such file or directory|error:|Error:)' serial.raw | tail -n 10 >&2 || :; fi
  fi
  if [[ -n ${routed:-} ]]; then timeout 8 "${device[@]}" reverse --remove tcp:22222 || bad=1; fi
  if [[ -n ${emupid:-} ]]; then
    if [[ -n ${ready:-} ]]; then timeout 8 "${device[@]}" emu kill || bad=1; fi
    stop_job "$emupid" 25 || bad=1
  fi
  if [[ -n ${vm:-} ]]; then
    if [[ -S $qmp ]]; then python3 vm-quit.py "$qmp" || bad=1; fi
    stop_job "$vm" 30 || bad=1
  fi
  if [[ -n ${proxypid:-} ]]; then stop_job "$proxypid" || bad=1; fi
  if [[ -n ${adbpid:-} ]]; then stop_job "$adbpid" || bad=1; fi
  for p in /proc/[0-9]*; do
    [[ ${p##*/} == 1 ]] || { echo "Remaining namespace process ${p##*/}"; bad=1; }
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
"$ADB" -L tcp:20738 nodaemon server >adb.log 2>&1 & adbpid=$!
for ((i=0; i<40; i++)); do
  kill -0 "$adbpid"
  listeners=$(ss -Hltnp 'sport = :20738')
  if [[ $listeners != *$'\n'* && $listeners =~ [[:blank:]]127\.0\.0\.1:20738[[:blank:]] && $listeners == *"pid=$adbpid,"* ]]; then break; fi
  sleep .25
done
if [[ $listeners == *$'\n'* || ! $listeners =~ [[:blank:]]127\.0\.0\.1:20738[[:blank:]] || $listeners != *"pid=$adbpid,"* ]]; then
  printf 'Private ADB listener validation failed (expected PID %s): %s\n' "$adbpid" "$listeners" >&2
  echo 'ADB listener ownership or address did not match; raw ADB output withheld.' >&2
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
  if grep -m1 -o 'W01_HOST_KEY ssh-rsa [A-Za-z0-9+/=]*' serial.raw | cut -d' ' -f2- > server.pub; then break; fi
  sleep 1
done
test -s server.pub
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
ssh_guest() { timeout 25 ssh "${sshopt[@]}" w01@127.0.0.1 "$@"; }
marker=issue123-$(python3 -c 'import uuid; print(uuid.uuid4().hex)')
reply=reply-$marker
ssh_guest "mkdir -p ~/agent; nohup python3 /etc/kelpi-model.py --prompt '$marker' --response '$reply' --gate /home/w01/release --receipts /home/w01/receipts --timeout 300 > /home/w01/model-url 2>/home/w01/model-error </dev/null &"
for ((i=0;i<30;i++)); do
  url=$(ssh_guest 'test -s ~/model-url && head -1 ~/model-url' 2>/dev/null) && break
  sleep 1
done
[[ $url =~ ^http://127\.0\.0\.1:[0-9]+/v1$ ]]
ssh_guest "python3 -c 'import json; print(json.dumps({\"providers\":{\"fixture\":{\"baseUrl\":\"$url\",\"api\":\"openai-completions\",\"apiKey\":\"synthetic\",\"models\":[{\"id\":\"fixture\"}]}}}))' > ~/agent/models.json; python3 -c 'import json,uuid; print(json.dumps({\"type\":\"session\",\"version\":3,\"id\":str(uuid.uuid4()),\"timestamp\":\"2024-01-01T00:00:00.000Z\",\"cwd\":\"/home/w01\"}))' > ~/session.jsonl; env PI_CODING_AGENT_DIR=/home/w01/agent hc run --bg --no-parent --no-notify --name w01-android-live --cwd /home/w01 pi --offline --no-extensions -e /etc/kelpi-bridge.ts --provider fixture --model fixture --session /home/w01/session.jsonl --no-mcp --no-skills --no-prompt-templates --no-context-files --no-approve --no-tools >/dev/null; hc ls --json" > core-before.json
address=$(python3 - <<'PY'
import json
import re

with open('core-before.json') as source:
    terminal, = json.load(source)['terminals']
    assert terminal['name'] == 'w01-android-live' and terminal['state'] == 'live'
    assert re.fullmatch(r't\d+[a-z]*', terminal['address'])
    print(terminal['address'])
PY
)
echo "Core 0.1.23 lists one live shell: $address"
sha256sum app-debug.apk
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
"${device[@]}" shell getprop ro.build.id
network_id=$(readlink /proc/self/ns/net)
adb_network_id=$(readlink "/proc/$adbpid/ns/net")
emu_network_id=$(readlink "/proc/$emupid/ns/net")
[[ $adb_network_id == "$network_id" && $emu_network_id == "$network_id" ]]
reverses=$("${device[@]}" reverse --list)
[[ -z $reverses ]]
python3 proxy-server.py >proxy.log 2>&1 & proxypid=$!
for ((i=0;i<40;i++)); do [[ -s proxy-ports ]] && break; kill -0 "$proxypid"; sleep .25; done
read -r proxy_port control_port <proxy-ports
[[ $proxy_port =~ ^[0-9]+$ && $control_port =~ ^[0-9]+$ ]]
control() { python3 - "$control_port" "$1" <<'PY'
import socket, sys
with socket.create_connection(('127.0.0.1', int(sys.argv[1])), timeout=5) as client:
    client.sendall((sys.argv[2] + '\n').encode())
    print(client.makefile().readline().strip())
PY
}
"${device[@]}" reverse --no-rebind tcp:22222 "tcp:$proxy_port"
routed=1
reverses=$("${device[@]}" reverse --list)
[[ $reverses == *" tcp:22222 tcp:$proxy_port" && $reverses != *$'\n'* ]]
packages=$("${device[@]}" shell pm list packages -u --user 0 jp.ydog.kelpi | tr -d '\r')
[[ -z $packages ]]
apk_size=$(stat -c %s app-debug.apk)
"${device[@]}" shell -T pm install -R --user 0 --pkg jp.ydog.kelpi -S "$apk_size" < app-debug.apk
"${device[@]}" shell input keyevent KEYCODE_WAKEUP
"${device[@]}" shell wm dismiss-keyguard
"${device[@]}" shell am start -W -n jp.ydog.kelpi/.MainActivity
python3 ui-setup.py start
fingerprint=$(ssh-keygen -lf kelpi.pub | cut -d' ' -f2)
ssh_guest 'umask 077; mkdir -p ~/.ssh; cat > ~/.ssh/authorized_keys' <kelpi.pub
setup_evidence() {
  python3 ui.py snapshot --address "$address" --reply "$reply" --evidence setup-failure.json || echo 'Android setup snapshot unavailable'
  local forwarded connected accepted
  forwarded=$(control forwarded 2>/dev/null) || forwarded=unavailable
  connected=$(control connected 2>/dev/null) || connected=unavailable
  printf 'App SSH proxy: %s, %s\n' "$forwarded" "$connected"
  if ssh_guest 'journalctl --no-pager -u sshd.service' >sshd.raw 2>/dev/null; then
    accepted=$(grep 'Accepted publickey for w01' sshd.raw | grep -Fc -- "$fingerprint" || :)
    printf 'Guest SSH acceptances for expected app key: %s\n' "$accepted"
  else
    echo 'Guest SSH authentication evidence unavailable'
  fi
}
connect_attempted=1
python3 ui.py connect --address "$address" --evidence connect.json
ssh_guest 'journalctl --no-pager -u sshd.service' >sshd.raw
grep 'Accepted publickey for w01' sshd.raw | grep -F "$fingerprint" >/dev/null
echo 'Guest accepted the Kelpi-generated RSA client key'
ssh_guest "hc get '$address' --json" >core-after.json
python3 - "$address" <<'PY'
import json
import sys

with open('core-after.json') as source:
    terminal = json.load(source)
    assert terminal['address'] == sys.argv[1] and terminal['name'] == 'w01-android-live'
    assert terminal['state'] == 'live' and terminal['pid'] > 0
print(f'Core still reports {sys.argv[1]} live after Android lists it')
PY
echo 'SETUP PASS: Android connected to disposable Core and selected Pi'
scenario_started=1
observe() { ssh_guest "python3 - '$address' '$marker' '$reply'" <observe.py; }
observe >before.json
python3 ui.py send --address "$address" --marker "$marker" --evidence send.json
python3 ui.py background --evidence background.json
for ((i=0;i<90;i++)); do
  observe >during.json
  if python3 -c 'import json; d=json.load(open("during.json")); assert d["receipts"] == 1 and d["prompts"] == 1' 2>/dev/null; then break; fi
  sleep 1
done
python3 -c 'import json; d=json.load(open("during.json")); assert d["receipts"] == 1 and d["prompts"] == 1 and d["replies"] == 0'
ssh_guest 'touch ~/release'
for ((i=0;i<90;i++)); do
  observe >settled.json
  if python3 -c 'import json; d=json.load(open("settled.json")); assert d["replies"] == 1' 2>/dev/null; then break; fi
  sleep 1
done
python3 -c 'import json; d=json.load(open("settled.json")); assert d["receipts"] == d["prompts"] == d["replies"] == 1'
case "$REPLAY_MODE" in
  settled-control)
    python3 ui.py settled-control --address "$address" --reply "$reply" --evidence before-cut.json
    python3 ui.py background --evidence before-cut-background.json
    restore_check=settled-control
    ;;
  hidden)
    restore_check=foreground
    echo 'Hidden variant: the guest settled, but Android receipt before the cut is unverified'
    ;;
  *) exit 2 ;;
esac
cut=$(control cut)
[[ $cut =~ ^cut:[1-9][0-9]*$ ]]
echo "TCP proxy $cut"
for ((i=0;i<30;i++)); do
  [[ $(control connected) == connected:0 ]] && break
  sleep .2
done
[[ $(control connected) == connected:0 ]]
[[ $(control restore) == ok ]]
# A new proxy connection while Kelpi is hidden witnesses automatic reconnect.
for ((i=0;i<90;i++)); do
  connected=$(control connected)
  [[ $connected =~ ^connected:[1-9][0-9]*$ ]] && break
  sleep 1
done
[[ $connected =~ ^connected:[1-9][0-9]*$ ]]
observe >after.json
python3 - <<'PY'
import json
before, after = (json.load(open(name)) for name in ('before.json', 'after.json'))
assert all(before[k] == after[k] for k in ('address', 'pid', 'start_ticks', 'session'))
assert after['prompts'] == after['replies'] == after['receipts'] == 1
print('PASS same live Pi address, PID, start ticks and session; one prompt, one reply, one model receipt')
PY
python3 ui.py "$restore_check" --address "$address" --reply "$reply" --evidence foreground.json
observe >final.json
python3 - <<'PY'
import json
a, b = (json.load(open(name)) for name in ('before.json', 'final.json'))
assert all(a[k] == b[k] for k in ('address', 'pid', 'start_ticks', 'session'))
assert b['prompts'] == b['receipts'] == b['replies'] == 1
print('PASS ordinary Kelpi visibly displays the completed reply on the same Pi without resend')
PY
product='PASS: completed Pi reply survives automatic SSH reconnect'
