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
source "$root/lease.sh"

cleanup() {
  local rc=$? bad=${app_cleanup_failed:-0}
  trap - EXIT ERR TERM INT
  printf 'PRODUCT %s (stage: %s)\n' "${product:-NOT RUN / NOT VERIFIED}" "${stage:-boundary}"
  if [[ -n ${witness_pid:-} ]]; then
    timeout 10 ssh "${sshopt[@]}" w01@127.0.0.1 'touch ~/.w01-inbox/monitor-stop; test ! -f ~/.w01-inbox/core.jsonl || tail -n 2000 ~/.w01-inbox/core.jsonl' > diagnostics/core.jsonl || bad=1
    wait "$witness_pid" || bad=1
    timeout 10 "${device[@]}" logcat -d -v epoch -t 1200 KelpiConnection:V ActivityTaskManager:I AndroidRuntime:W '*:S' > diagnostics/android.log || bad=1
  fi
  if [[ -n ${installed:-} ]]; then timeout 30 "${device[@]}" uninstall jp.ydog.kelpi || bad=1; fi
  if [[ -n ${routed:-} ]]; then timeout 8 "${device[@]}" reverse --remove tcp:22222 || bad=1; fi
  if [[ -n ${fixture_started:-} ]]; then ssh_guest "inbox-lease stop" || bad=1; fi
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
stage=lease-setup
trap 'exit 124' TERM INT
trap 'echo "Replay failed at line $LINENO (exit $?)" >&2' ERR
lease_loopback
lease_android_setup
lease_start_adb --one-device kelpi170-no-usb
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
start=start
if [[ $MODE == metadata ]]; then start=metadata-start; fi
if [[ $MODE == removal ]]; then start=removal-start; fi
if [[ $MODE == status && ! $GET_ONCE ]]; then start=status-start; fi
if [[ $LIVE_ACTIVITY ]]; then start='status-start activity'; fi
if [[ $LIVE_HISTORY ]]; then start='status-start history'; fi
if ! ssh_guest 'set -eu; test "$(id -u)" -ne 0; test "$HOME" = /home/w01; test "$XDG_RUNTIME_DIR" = /run/w01-core; test -z "${HC_SOCKET-}${HC_SESSION-}"; test "$(hc --version)" = "hc 0.1.23"; test "$(herdr-app --version)" = "herdr-app 0.1.21"; test "$(pi --version)" = "1.10.0"; inbox-lease '"$start" > fixture.json; then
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
lease_verify_android
ready=1
lease_verify_network
lease_versions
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
[[ ( $MODE == product || $MODE == metadata || $MODE == status || $MODE == removal ) && -f app-debug.apk ]]
stage=candidate-install
"${device[@]}" reverse --no-rebind tcp:22222 tcp:22222
routed=1
reverses=$("${device[@]}" reverse --list)
[[ $reverses == *' tcp:22222 tcp:22222' && $reverses != *$'\n'* ]]
echo 'One fixed loopback mapping to the guest OpenSSH port'
"${device[@]}" install app-debug.apk
installed=1
if [[ $MODE == removal || ( $MODE == status && ! $GET_ONCE && ! $LIVE_HISTORY ) ]]; then
  "${device[@]}" shell wm size 1080x2400
fi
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
clock_sample() {
  local guest android
  printf 'lease_before_ns=%s\n' "$(date +%s%N)"
  guest=$(timeout 8 ssh "${sshopt[@]}" w01@127.0.0.1 'date +%s%N') || return
  printf 'guest_ns=%s\n' "$guest"
  printf 'lease_after_guest_ns=%s\n' "$(date +%s%N)"
  android=$(timeout 8 "${device[@]}" shell date +%s%N) || return
  printf 'android_ns=%s\n' "$android"
  printf 'lease_after_android_ns=%s\n' "$(date +%s%N)"
}
stage=ordinary-first-launch-and-ssh-setup
if [[ $STATUS_WITNESS ]]; then
  mkdir -m 700 diagnostics
fi
launch
python3 -EBs drive.py setup
# Guest authorizes only the fresh UI-generated public key; no app files are injected.
ssh-keygen -lf kelpi.pub >/dev/null
if [[ $LIVE_HISTORY ]]; then
  ssh_guest 'umask 077; mkdir -p ~/.ssh; tee ~/.ssh/authorized_keys >/dev/null' < kelpi.pub
  stage=seeded-history-and-exact-drafts
  python3 -EBs status_ui.py history-prepare
  stage=inbox-status-and-history-switch
  ssh_guest 'inbox-lease status-open-dialog'
  python3 -EBs status_ui.py history-switch
  ssh_guest 'inbox-lease status-dismiss-dialog'
  python3 -EBs status_ui.py idle
  snapshot after-history
  stage=complete
  product='PASS: exact Pi Inbox activity and live history, isolated drafts, no prompt or journal writes'
  exit 0
fi
if [[ $MODE == status ]]; then
  printf 'restrict,port-forwarding,command="inbox-lease status-proxy" %s\n' "$(<kelpi.pub)" |
    ssh_guest 'umask 077; mkdir -p ~/.ssh; tee ~/.ssh/authorized_keys >/dev/null'
  if [[ $STATUS_WITNESS ]]; then
    {
      clock_sample
      "${device[@]}" shell wm size
      "${device[@]}" shell wm density
    } > diagnostics/clock-and-viewport.txt
    ssh_guest 'inbox-lease status-witness'
    timeout 240 ssh "${sshopt[@]}" w01@127.0.0.1 'inbox-lease status-monitor' > diagnostics/bridge.jsonl &
    witness_pid=$!
  fi
  if [[ $GET_ONCE ]]; then
    stage=get-exact-alpha-draft-before-arm
    python3 -EBs status_ui.py get-prepare
    snapshot before-get
    stage=get-hold-and-inject
    ssh_guest 'inbox-lease status-get-arm'
    python3 -EBs status_ui.py get-held
    ssh_guest 'inbox-lease status-get-release'
    stage=get-genuine-recovery
    get_rc=0
    if [[ $GET_ONCE == baseline ]]; then
      python3 -EBs status_ui.py get-unavailable || get_rc=$?
    fi
    ssh_guest 'inbox-lease status-get-recovered'
    snapshot after-get
    if (( get_rc != 0 )); then exit "$get_rc"; fi
    stage=get-route-after-genuine-recovery
    if [[ $GET_ONCE == baseline ]]; then
      python3 -EBs status_ui.py get-still-unavailable
    else
      python3 -EBs status_ui.py get-open
    fi
    stage=get-inbox-and-explicit-reselection
    python3 -EBs status_ui.py "get-reselect-$GET_ONCE"
    snapshot after-reselect
    stage=complete
    product="PASS: $GET_ONCE one-shot Alpha get outcome; same Core and Pi, exact draft, no prompt"
    exit 0
  fi
  if [[ $LIVE_ACTIVITY ]]; then
    stage=inbox-idle-and-needs-input
    python3 -EBs status_ui.py idle-connect
    ssh_guest 'inbox-lease status-open-dialog'
    python3 -EBs status_ui.py needs-input
    ssh_guest 'inbox-lease status-dismiss-dialog'
    python3 -EBs status_ui.py idle
  fi
  stage=inbox-working-before-failure
  prompt=w01control$(date +%s%N)
  ssh_guest 'inbox-lease status-hold'
  python3 -EBs status_ui.py send "$prompt"
  stage=inbox-stale-during-failed-list
  ssh_guest "inbox-lease status-arm $STATUS_FAULT"
  if [[ $STATUS_FAULT == fault ]]; then
    python3 -EBs status_ui.py stale
    stage=inbox-working-after-list-retry
    ssh_guest 'inbox-lease status-clear'
  else
    python3 -EBs status_ui.py working
    stage=inbox-working-after-unmodified-list
  fi
  python3 -EBs status_ui.py working
  ssh_guest "inbox-lease status-trace $STATUS_FAULT"
  if [[ $STATUS_FAULT == fault ]]; then
    echo 'STATUS PASS: exact Alpha Working -> stale Unknown -> Working before model release'
  else
    echo 'CONTROL STATUS PASS: unmodified list; Alpha still Working before model release'
  fi
  ssh_guest 'inbox-lease status-release'
  check_rc=0
  if [[ $LIVE_ACTIVITY ]]; then
    stage=completed-response-and-exact-selection
    python3 -EBs status_ui.py done "$prompt" || check_rc=$?
  else
    stage=exact-agent-draft-restoration
    python3 -EBs status_ui.py draft "$prompt" || check_rc=$?
  fi
  ssh_guest "inbox-lease status-verify $prompt"
  ssh_guest 'inbox-lease status-snapshot' > final.json
  python3 - <<'CHECK'
import json
from pathlib import Path

before, after = (json.loads(Path(f).read_text())['pi'] for f in ('baseline.json', 'final.json'))
assert len(before) == len(after) == 2 and before[1] == after[1], 'Beta identity/history changed'
for field in ('terminal', 'space', 'rootPid', 'rootTicks', 'foregroundPid', 'pid', 'startTicks', 'sessionId'):
    assert before[0][field] == after[0][field], f'Alpha changed {field}'
print('Both Pi identities unchanged; Beta history digest unchanged')
CHECK
  if (( check_rc != 0 )); then exit "$check_rc"; fi
  stage=complete
  if [[ $LIVE_ACTIVITY ]]; then
    product='PASS: four live statuses, stale Unknown, exact agent selection, and one intended prompt'
  else
    product="PASS: $STATUS_FAULT list scenario, exact original draft, empty Beta composer, no extra delivery"
  fi
  exit 0
fi
ssh_guest 'umask 077; mkdir -p ~/.ssh; tee ~/.ssh/authorized_keys >/dev/null' < kelpi.pub
if [[ $MODE == removal ]]; then
  stage=two-live-agents-and-neighbor-draft
  python3 -EBs removal_ui.py before
  snapshot before-removal
  stage=core-terminal-removal
  ssh_guest 'inbox-lease remove-terminal'
  ssh_guest 'inbox-lease after-removal' > removed.json
  stage=ordinary-apk-observes-omission
  python3 -EBs removal_ui.py after
  stage=final-host-controls
  ssh_guest 'inbox-lease after-removal' > final.json
  cmp removed.json final.json
  python3 - <<'CHECK'
import json
from pathlib import Path

before, after = (json.loads(Path(f).read_text()) for f in ('baseline.json', 'final.json'))
assert after['pi'] == [before['pi'][1]], 'Beta identity or session history changed'
assert before['modelBytes'] == after['modelBytes'] == 0, 'unexpected model request'
print('Independent Core reads: Alpha absent from live and all records; Beta live with unchanged Pi identity and journal; zero model requests')
CHECK
  stage=complete
  product='PASS: actual Core terminal removal reflected in both scopes; surviving Pi and exact draft unchanged; zero prompt delivery'
  exit 0
fi
if [[ $MODE == metadata ]]; then
  stage=original-agent-pin-and-live-unread
  python3 -EBs drive.py metadata-pin
  ssh_guest 'inbox-lease status-open-dialog'
  python3 -EBs drive.py metadata-unread
  ssh_guest 'inbox-lease status-dismiss-dialog'
fi
stage=original-inbox-and-unsent-draft
python3 -EBs drive.py write
snapshot before-exit
stage=normal-pi-exit-same-terminal
ssh_guest 'inbox-lease exit-original'
python3 -EBs drive.py removed
if [[ $MODE == metadata ]]; then
  stage=original-row-omission
  python3 -EBs drive.py metadata-omitted
fi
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
if [[ $MODE == metadata ]]; then
  product='PASS: original Pi pinned and unread; old route unavailable and row omitted; same-address replacement unpinned and read, opened only by explicit tap; empty composer; no history writes or model requests'
else
  product='PASS: same-terminal Pi replacement; old route unavailable without composer or Send; refreshed Inbox required explicit tap; replacement composer empty; no session-history writes or model requests'
fi
