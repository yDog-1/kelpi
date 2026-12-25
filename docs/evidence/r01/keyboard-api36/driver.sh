# Appended inside W01's verified private lease, after ui.py start.
ssh_guest 'umask 077; mkdir -p ~/.ssh; cat > ~/.ssh/authorized_keys' < kelpi.pub
python3 ui.py connect "$address" "$space"
control=w01control$(date +%s)
python3 ui.py positive "$control"

a() { "${device[@]}" shell "$@"; }
tap() { python3 -c 'import sys, ui; ui.tap(ui.lookup("text", sys.argv[1]))' "$1"; }
capture() {
  ssh_guest "set -e; cd ~/.w01-stale-send; hc ls --json; head -1 Alpha/session.jsonl | sha256sum; cut -d' ' -f22 /proc/$pi_pid/stat; cat requests.jsonl; for t in t1 t2; do echo \"== \$t\"; hc read \"\$t\" --lines 100; done" > "$1"
  ssh_guest 'cat ~/.w01-stale-send/Alpha/session.jsonl' > "$1.jsonl"
}
identity() { ssh_guest 'set -e; hc get t2 --json; hc get t1 --json' > "$1"; }
ime() {
  local state
  state=$(a dumpsys input_method)
  [[ $state == *"mInputShown=$1"* ]]
  if [[ $1 == true ]]; then
    [[ $state == *'mCurId=com.android.inputmethod.latin/.LatinIME'* ]]
    [[ $state == *'mServedView=org.connectbot.terminal.ImeInputView'* ]]
  fi
  echo "Terminal IME shown: $1"
}
type_keys() {
  python3 - "$1" "$2" <<'PY'
import sys
from ui import shell

mode, text = sys.argv[1:]
if mode == 'ime':
    rows = [('qwertyuiop', 24, 687), ('asdfghjkl', 49, 750), ('zxcvbnm', 78, 816),
            (' ', 270, 880), ('\n', 501, 750)]
    taps = {c: f'input tap {round(2 * (x + 48.6 * i))} {2 * y}'
            for row, x, y in rows for i, c in enumerate(row)}
    shell('; '.join(taps[c] for c in text))
elif mode == 'keys':
    special = {' ': 'SPACE', '\n': 'ENTER'}
    shell('input keyboard keyevent ' + ' '.join('KEYCODE_' + special.get(c, c.upper()) for c in text))
else:
    raise ValueError(mode)
PY
}

capture before
identity initial-id
tap 'Open terminal'
sleep 2
tap Keyboard
sleep 1
a input tap 402 1200
sleep 1
a settings put secure show_ime_with_hard_keyboard 1
sleep 2
ime true
type_keys ime kelpiethzdls
sleep 1
ssh_guest 'set -e; hc read t2 | grep -F kelpiethzdls; test "$(wc -l < ~/.w01-stale-send/requests.jsonl)" = 1'
echo 'Pi editor contains first token before Return; one model request'
type_keys ime $'\n'
sleep 3
capture ime
a input tap 316 594
sleep 1
ime false
type_keys keys $'kelpivczvrwz\n'
sleep 3
capture keys

a input tap 100 594
sleep 1
tap t1
sleep 2
a 'input tap 135 1106; sleep 2; input tap 316 594; sleep 2'
ime true
type_keys ime $'echo wyukcrq\n'
sleep 1
capture shell
a input tap 316 594
sleep 1
ime false
type_keys keys $'echo coigdrj\n'
sleep 2
capture final
identity end-id

a 'input tap 100 594; sleep 1; input tap 122 384; sleep 2'
python3 -c 'import ui; print(ui.lookup("text", "Connect")["text"])'
capture detached
identity detached-id
python3 check.py "$control"
product='PASS: terminal keyboard routing'
"${device[@]}" uninstall jp.ydog.kelpi
ssh_guest 'stale-send stop'
