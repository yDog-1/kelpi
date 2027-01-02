#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
ulimit -c 0
if [[ ${1:-} != inner ]]; then
  scenario=stale
  if [[ $# == 2 && ( $2 == hidden || $2 == review || $2 == live || $2 == subscription || $2 == image ) ]]; then
    scenario=$2
    set -- "$1"
  fi
  [[ $# == 1 && $EUID != 0 ]] || { echo 'Run unprivileged: bash replay.sh /path/to/app-debug.apk [subscription|hidden|review|live|image]' >&2; exit 2; }
  : "${W01_NIXPKGS:?}" "${W01_CORE:?}" "${W01_HERDR:?}" "${W01_PI:?}" "${W01_PYTHON:?}" "${W01_XVFB:?}" "${W01_MESA:?}" "${ANDROID_HOME:?}" "${W01_EMULATOR:?}" "${W01_IMAGE:?}"
  [[ $W01_NIXPKGS == /nix/store/* && $W01_CORE == /nix/store/* && $W01_HERDR == /nix/store/* && $W01_PI == /nix/store/* && $W01_PYTHON == /nix/store/* && $W01_XVFB == /nix/store/* && $W01_MESA == /nix/store/* ]]
  [[ $("$W01_CORE/bin/hc" --version) == 'hc 0.1.23' ]]
  src=$(dirname "$(readlink -f "$0")")
  sdk=$(realpath "$ANDROID_HOME")
  emulator=$(realpath "$W01_EMULATOR")
  image=$(realpath "$W01_IMAGE")
  apk=$(realpath "$1")
  expected=${W01_APK_SHA256:-116443b62457a2eaadaf5d4b7aba5c9824b79311f6286e5eb825915b3e5e3a7e}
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
  cp "$src"/{replay.sh,guest.nix,ui.py,vm-quit.py} .
  cp "$src/../../android-replay/lease.sh" .
  if [[ $scenario == hidden || $scenario == review || $scenario == live ]]; then
    cp "$src"/../../r01/reconnect/{scenario.sh,relay.py,review.py} .
    if [[ $scenario == live ]]; then cp "$src/live.sh" .; fi
  fi
  mkdir fixture
  cp "$src/../../s04-view/fixture.py" fixture/s04.py
  cp "$src"/{fixture.py,model.py} fixture/
  if [[ $scenario == image ]]; then
    cp "$src/../../248/replay.py" .
    cp "$src/../../terminal-paste-capture.py" fixture/paste.py
    python3 -B replay.py instrument "$src/../../../../host/pi/kelpi-bridge.ts" > bridge.ts
  elif [[ $scenario == live ]]; then
    python3 -B "$src/../../b02/instrument-bridge.py" "$src/../../../../host/pi/kelpi-bridge.ts" > bridge.ts
    cp "$src/../../b02/check-bridge-audit.py" .
  else
    cp "$src/../../../../host/pi/kelpi-bridge.ts" bridge.ts
  fi
  cp "$apk" app-debug.apk
  printf '%s  app-debug.apk\n' "$expected" | sha256sum --check
  ssh-keygen -q -t ed25519 -N '' -C w01-disposable-provision -f client
  timeout -k 10 240 nix-build --timeout 120 --builders '' --option substitute false \
    --arg nixpkgs "$W01_NIXPKGS" --argstr core "$W01_CORE" --argstr herdr "$W01_HERDR" \
    --argstr pi "$W01_PI" --argstr python "$W01_PYTHON" --argstr xvfb "$W01_XVFB" --argstr mesa "$W01_MESA" \
    --argstr fixture "$PWD/fixture" --argstr bridge "$PWD/bridge.ts" \
    --argstr clientKey "$PWD/client.pub" guest.nix -o vm
  for ns in user net pid mnt; do
    id=$(readlink "/proc/self/ns/$ns")
    printf -v "parent_$ns" '%s' "$id"
    export "parent_$ns"
  done
  parent_proc=$(stat -Lc '%d:%i' /proc)
  parent_tmp=$(stat -Lc '%d:%i' /tmp)
  timeout -k 20 900 env -i PATH="$PATH" HOME="$PWD" parent_user="$parent_user" parent_net="$parent_net" \
    parent_pid="$parent_pid" parent_mnt="$parent_mnt" parent_proc="$parent_proc" parent_tmp="$parent_tmp" \
    scenario="$scenario" SDK="$sdk" EMULATOR="$emulator" ADB="$sdk/platform-tools/adb" IMAGE="$image" \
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
source "$root/lease.sh"
cleanup() {
  local rc=$? bad=${app_cleanup_failed:-0}
  trap - EXIT ERR TERM INT
  if [[ -z ${product:-} ]] && declare -F app_log >/dev/null; then app_log || :; fi
  printf 'PRODUCT %s\n' "${product:-NOT VERIFIED}"
  if [[ -n ${routed:-} ]]; then timeout 8 "${device[@]}" reverse --remove tcp:22222 || bad=1; fi
  if [[ -n ${relaypid:-} ]]; then stop_job "$relaypid" || bad=1; fi
  lease_cleanup || bad=1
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
lease_loopback
lease_android_setup
lease_start_adb
lease_start_vm
for ((i=0;i<200;i++)); do
  kill -0 "$vm"; kill -0 "$emupid"
  if grep -m1 -o 'W01_HOST_KEY ssh-rsa [A-Za-z0-9+/=]*' serial.raw | cut -d' ' -f2- > server.pub &&
     ssh-keygen -lf server.pub >/dev/null 2>&1; then break; fi
  sleep 1
done
ssh-keygen -lf server.pub >/dev/null
lease_verify_vm
ssh_guest() { timeout 120 ssh "${sshopt[@]}" w01@127.0.0.1 "$@"; }
start_command='stale-send start'
if [[ $scenario == image ]]; then start_command='stale-send start image'; fi
if ! ssh_guest 'set -eu; test "$(id -u)" -ne 0; test "$HOME" = /home/w01; test "$XDG_RUNTIME_DIR" = /run/w01-core; test -z "${HC_SOCKET-}${HC_SESSION-}"; test "$(hc --version)" = "hc 0.1.23"; test "$(herdr-app --version)" = "herdr-app 0.1.21"; test "$(pi --version)" = "1.10.0"; '"$start_command" > fixture.json; then
  ssh_guest 'for f in ~/.w01-stale-send/xvfb.log ~/.w01-stale-send/desktop.log; do echo "Guest setup log: ${f##*/}"; tail -n 15 "$f" 2>/dev/null || :; done' || :
  exit 1
fi
read -r address pi_pid space < <(python3 - <<'PY'
import json, re
entries = json.load(open('fixture.json'))
e = entries[0]
assert re.fullmatch(r't\d+[a-z]*', e['terminal']) and isinstance(e['pid'], int)
print(e['terminal'], e['pid'], 'W01-' + e['name'])
PY
)
[[ -n $address && -n $pi_pid && -n $space ]]
echo "Fixture ready: $space / $address, Pi PID $pi_pid"
sha256sum app-debug.apk
lease_verify_android
ready=1
lease_verify_network
lease_versions
reverses=$("${device[@]}" reverse --list)
[[ -z $reverses ]]
handler=android
port=22222
if [[ $scenario == hidden || $scenario == review || $scenario == live ]]; then
  handler=reconnect
  port=22223
  if [[ $scenario == live ]]; then export RELAY_HOLD_AFTER_CUT=1; fi
  python3 relay.py & relaypid=$!
  timeout 5 bash -c 'until test -e listening; do sleep .1; done'
fi
"${device[@]}" reverse --no-rebind tcp:22222 "tcp:$port"
routed=1
reverses=$("${device[@]}" reverse --list)
[[ $reverses == *" tcp:22222 tcp:$port" && $reverses != *$'\n'* ]]
packages=$("${device[@]}" shell pm list packages -u --user 0 jp.ydog.kelpi | tr -d '\r')
[[ -z $packages ]]
apk_size=$(stat -c %s app-debug.apk)
"${device[@]}" shell -T pm install -R --user 0 --pkg jp.ydog.kelpi -S "$apk_size" < app-debug.apk
"${device[@]}" shell input keyevent KEYCODE_WAKEUP
"${device[@]}" shell wm dismiss-keyguard
"${device[@]}" shell am start -W -n jp.ydog.kelpi/.MainActivity
python3 ui.py start
fingerprint=$(ssh-keygen -lf kelpi.pub | cut -d' ' -f2)
if [[ $scenario == subscription ]]; then
  ssh_guest 'touch ~/.w01-stale-send/subscription-mode'
fi
if [[ $scenario == image ]]; then handler=reconnect; fi
printf 'command="stale-send %s" %s\n' "$handler" "$(<kelpi.pub)" | ssh_guest 'umask 077; mkdir -p ~/.ssh; cat > ~/.ssh/authorized_keys'
if [[ $scenario == image ]]; then
  python3 -B replay.py run "${sshopt[@]}"
  product='PASS: ordinary saved-host picker, image admission and receipts, and raw PTY paste'
  app_cleanup_failed=0
  "${device[@]}" uninstall jp.ydog.kelpi || app_cleanup_failed=1
  ssh_guest 'stale-send stop' || app_cleanup_failed=1
  exit
fi
python3 ui.py connect "$address" "$space"
control=w01control$(date +%s%N)
if [[ $scenario == hidden || $scenario == review || $scenario == live ]]; then
  if [[ $scenario == live ]]; then source ./live.sh; else source ./scenario.sh; fi
  exit "$result"
fi
stale=w01stale$(date +%s%N)
if ! python3 ui.py positive "$control"; then
  ssh_guest "date -Ins; hc ls --json; hc get '$address' --json; ps -eo pid,ppid,pgid,sid,stat,comm" || :
  exit 1
fi
ssh_guest "stale-send verify '$control' 1"
python3 ui.py stage "$stale"
ssh_guest "stale-send park '$address' '$pi_pid'"
result=0
if [[ $scenario == subscription ]]; then
  python3 ui.py tap --arm-ssh "${sshopt[@]}" && python3 ui.py reject || result=1
else
  python3 ui.py tap && python3 ui.py reject || result=1
fi
sleep 3
ssh_guest "stale-send verify '$stale' 0" || result=1
echo 'Quarantined gate trace (held event channel versus tap-request/tap-ok RPC IDs; trace does not establish where the app applied a layout):'
ssh_guest 'cd ~/.w01-stale-send && cat gate.log' || result=1
if [[ $scenario == subscription ]]; then
  (( result == 0 )) || exit 1
  ssh_guest 'cd ~/.w01-stale-send && test ! -e released && grep -q "^held .* event " gate.log && ! grep -Eq "^(invalid|error|missed|tap-invalid) " gate.log && awk '\''$1 == "tap-request" && $3 == "terminal.get" { requested[$2] = 1 } $1 == "tap-ok" && $3 == "terminal.get" && requested[$2] { terminal = $2 } $1 == "tap-request" && $3 == "doc.get" && terminal != "" && $2 != terminal { doc[$2] = 1 } $1 == "tap-ok" && $3 == "doc.get" && doc[$2] { found = 1 } END { exit !found }'\'' gate.log'
  ssh_guest 'cd ~/.w01-stale-send && touch release && timeout 5 bash -c "until test -f released; do sleep .1; done"'
else
  ssh_guest 'cd ~/.w01-stale-send && test ! -e released && grep -q "^parked .* doc.get$" gate.log && ! grep -Eq "^(invalid|error) " gate.log && grep -q "^ok .* terminal.list$" gate.log && grep -q "^ok .* terminal.get$" gate.log && touch release && timeout 5 bash -c "until test -f released; do sleep .1; done"'
  (( result == 0 )) || exit 1
fi
python3 ui.py prepare
echo 'Final pre-direct sample after navigation'
ssh_guest "stale-send verify '$stale' 0"
python3 ui.py direct
ssh_guest "stale-send verify '$stale directmarker' 1"
sleep 6
ssh_guest "stale-send verify '$stale directmarker' 1 && stale-send verify '$stale' 1"
ssh_guest "stale-send inspect" > fixture-after.json
product='PASS: stale scoped send refused, then explicit direct send completed'
app_cleanup_failed=0
"${device[@]}" uninstall jp.ydog.kelpi || app_cleanup_failed=1
ssh_guest 'stale-send stop' || app_cleanup_failed=1
