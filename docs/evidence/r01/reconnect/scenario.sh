# Sourced after W01 connects the ordinary launcher to the disposable Pi.
pid=$("${device[@]}" shell pidof jp.ydog.kelpi)
app_log() { timeout 8 "${device[@]}" logcat -d --pid="$pid" -s KelpiConnection:I; }
activity() {
  local i
  for ((i=0; i<40; i++)); do
    if app_log | grep 'activity ' | tail -1 | grep -q "activity $1"; then return; fi
    sleep .2
  done
  echo "No activity $1 event" >&2
  return 1
}
foreground() {
  "${device[@]}" shell am start -W -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER -f 0x10200000 -n jp.ydog.kelpi/.MainActivity
  activity visible
}

echo "Reconnect scenario: $scenario"
activity visible
ssh_guest 'cd ~/.w01-stale-send && test -s connection && cp connection original && touch hold'
python3 review.py send "$control"
if ! ssh_guest 'cd ~/.w01-stale-send && timeout 30 bash -c "until test -s requests.jsonl; do sleep .1; done"'; then
  echo 'No confirmed model request after Send' >&2
  python3 review.py diagnose "$control" || :
  ssh_guest "stale-send verify '$control' 1" || :
  exit 1
fi
"${device[@]}" shell input keyevent KEYCODE_HOME
activity hidden
echo 'Activity hidden; model request held; releasing'
ssh_guest "rm ~/.w01-stale-send/hold && stale-send completed '$control'"
if [[ $scenario == review ]]; then
  foreground
  python3 review.py inspect "$control" || exit 1
  echo 'Pre-cut control: same Pi shows exact finished reply'
  "${device[@]}" shell input keyevent KEYCODE_HOME
fi
activity hidden
ssh_guest 'cd ~/.w01-stale-send && cmp original connection'
touch cut
timeout 5 bash -c 'until test -e cut-ok; do sleep .1; done'
ssh_guest 'cd ~/.w01-stale-send && timeout 45 bash -c "while cmp -s original connection; do sleep .1; done" && test -s connection'
activity hidden
echo 'New authenticated Kelpi Core SSH connection while hidden'
foreground
result=0
python3 review.py inspect "$control" || result=$?
app_log
[[ $pid == "$("${device[@]}" shell pidof jp.ydog.kelpi)" ]]
ssh_guest "stale-send completed '$control'"
case $result in
  0) product='PASS: matching completed reply';;
  42) product='FAIL: same terminal but matching finished response absent';;
  *) exit "$result";;
esac
app_cleanup_failed=0
"${device[@]}" uninstall jp.ydog.kelpi || app_cleanup_failed=1
ssh_guest 'stale-send stop' || app_cleanup_failed=1
