# Sourced inside the isolated W01 lease after connecting the ordinary launcher.
pid=$("${device[@]}" shell pidof jp.ydog.kelpi)
app_log() { timeout 8 "${device[@]}" logcat -d --pid="$pid" -s KelpiConnection:I; }
activity() {
  for ((i=0; i<40; i++)); do
    if app_log | grep 'activity ' | tail -1 | grep -q "activity $1"; then return; fi
    sleep .2
  done
  echo "No activity $1 event" >&2; return 1
}
foreground() {
  "${device[@]}" shell am start -W -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER -f 0x10200000 -n jp.ydog.kelpi/.MainActivity
  activity visible
}
wait_keyguard() {
  local expected=$1 state
  for ((i=0; i<40; i++)); do
    state=$("${device[@]}" shell dumpsys trust | tr -d '\r')
    if grep -q "deviceLocked=$expected," <<< "$state"; then
      printf 'Android trust deviceLocked=%s\n' "$expected"; return 0
    fi
    sleep .25
  done
  printf 'Android trust did not confirm deviceLocked=%s\n' "$expected" >&2
  return 1
}
fgs_present() {
  "${device[@]}" shell dumpsys activity services jp.ydog.kelpi/.SshConnectionService | tr -d '\r' | grep -q 'isForeground=true'
}
attempts() {
  local logs count
  logs=$(app_log) || return 1
  count=$(grep -c 'SSH attempt=.* starting' <<< "$logs") || :
  printf '%s\n' "$count"
}

echo 'Live replay: app switch, secure test keyguard, hidden TCP cut and explicit disconnect'
activity visible
fgs_present
echo 'Android reports connection foreground service present'
initial_attempts=$(attempts)
ssh_guest 'cd ~/.w01-stale-send && test -s connection && cp connection original'
"${device[@]}" shell am start -W -a android.settings.SETTINGS
activity hidden
"${device[@]}" shell dumpsys activity activities | grep -E "mResumedActivity.*com.android.settings|topResumedActivity.*com.android.settings"
ssh_guest 'cd ~/.w01-stale-send && cmp original connection'
foreground
ssh_guest 'cd ~/.w01-stale-send && cmp original connection'
[[ $(attempts) == "$initial_attempts" ]]
echo 'Settings switch returned to the same activity process and Core SSH connection'
[[ $pid == "$("${device[@]}" shell pidof jp.ydog.kelpi)" ]]
"${device[@]}" shell locksettings set-pin 2468
"${device[@]}" shell locksettings verify --old 2468
"${device[@]}" shell input keyevent KEYCODE_SLEEP
activity hidden
"${device[@]}" shell input keyevent KEYCODE_WAKEUP
wait_keyguard 1
ssh_guest 'cd ~/.w01-stale-send && cmp original connection'
"${device[@]}" shell input swipe 500 1600 500 500 400
"${device[@]}" shell input text 2468
"${device[@]}" shell input keyevent KEYCODE_ENTER
wait_keyguard 0
foreground
ssh_guest 'cd ~/.w01-stale-send && cmp original connection'
[[ $(attempts) == "$initial_attempts" ]]
fgs_present
echo 'Secure lock and unlock preserved the same authenticated Core SSH connection'
ssh_guest 'cd ~/.w01-stale-send && test ! -e request-ops && touch hold-tail'
python3 review.py send "$control"
ssh_guest 'cd ~/.w01-stale-send && timeout 30 bash -c "until test -s requests.jsonl && test -e first-fragment; do sleep .1; done"'
python3 review.py diagnose "$control"
echo 'Model flushed first response fragment before lock and TCP cut'
"${device[@]}" shell input keyevent KEYCODE_SLEEP
activity hidden
"${device[@]}" shell input keyevent KEYCODE_WAKEUP
wait_keyguard 1
ssh_guest 'cd ~/.w01-stale-send && cmp original connection'
touch cut
timeout 5 bash -c 'until test -e cut-ok; do sleep .1; done'
ssh_guest "rm ~/.w01-stale-send/hold-tail && stale-send completed '$control'"
wait_keyguard 1
touch allow-reconnect
ssh_guest 'cd ~/.w01-stale-send && timeout 60 bash -c "while cmp -s original connection; do sleep .1; done" && test -s connection'
wait_keyguard 1
activity hidden
echo 'Turn completed before reconnect was allowed; new authenticated SSH transport while securely locked; TCP proxy cut, not radio loss'
fgs_present
"${device[@]}" shell input swipe 500 1600 500 500 400
"${device[@]}" shell input text 2468
"${device[@]}" shell input keyevent KEYCODE_ENTER
wait_keyguard 0
foreground
result=0
python3 review.py inspect "$control" || result=$?
if (( result != 0 )); then
  status_check_used=1
  python3 - <<'PY2'
from ui import find, load, lookup, nodes, tap

snapshot = nodes()
if not find(snapshot, "text", "Connected") or not find(snapshot, "text", load()["address"] + " (selected)"):
    raise RuntimeError("Expected connected original terminal before status check")
if not any(find(snapshot, 'text', label) for label in (
        'Response interrupted.', 'Send outcome unknown. It may have been received; it will not be resent automatically.') ):
    raise RuntimeError('No interrupted or uncertain response; refusing status action')
tap(lookup('text', 'Reconnect', enabled=True))
print('Explicit chat Reconnect status check; no Send tapped')
PY2
  result=0
  python3 review.py inspect "$control" || result=$?
fi
ssh_guest "stale-send completed '$control'"
[[ $pid == "$("${device[@]}" shell pidof jp.ydog.kelpi)" ]]
if (( result != 0 )); then
  echo "Recovered UI check failed: $result" >&2
  exit "$result"
fi
python3 - <<'PY'
from ui import lookup, tap

tap(lookup('text', 'Disconnect', enabled=True))
lookup('text', 'Disconnected')
print('Explicit in-app Disconnect reached Disconnected')
PY
# Start the observation window after all proxied streams close.
timeout 20 bash -c 'until test "$(grep -c "^open$" relay-events)" = "$(grep -c "^close$" relay-events)"; do sleep .2; done'
cp relay-events disconnected-events
disconnected_attempts=$(attempts)
sleep 120
cmp relay-events disconnected-events
[[ $(attempts) == "$disconnected_attempts" ]]
service_dump=$("${device[@]}" shell dumpsys activity services jp.ydog.kelpi/.SshConnectionService) || exit 1
if grep -q 'isForeground=true' <<< "$service_dump"; then echo 'Foreground service still present after Disconnect' >&2; exit 1; fi
echo 'Android reports no connection foreground service; no extra SSH attempt logged'
ssh_guest "stale-send completed '$control'"
ssh_guest 'cat ~/.w01-stale-send/request-ops' > request-ops
python3 check-bridge-audit.py request-ops --attest-complete
if (( ${status_check_used:-0} )); then grep -qx 'status' request-ops; fi
echo 'Audit scope: one fixture Pi, instrumented scratch bridge, log absent before send, same Pi identity after observation'
echo 'No proxied SSH connection reopened during 120 seconds after Disconnect; original Pi still live and transcript/model counts unchanged'
"${device[@]}" shell locksettings clear --old 2468
product='PASS: app switch, secure keyguard, hidden TCP reconnect, same Pi and explicit disconnect'
app_cleanup_failed=0
"${device[@]}" uninstall jp.ydog.kelpi || app_cleanup_failed=1
ssh_guest 'stale-send stop' || app_cleanup_failed=1
