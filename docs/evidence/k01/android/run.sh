#!/usr/bin/env bash
set -euo pipefail
umask 077
root=$(dirname "$(realpath "$0")")
adb=("$ANDROID_HOME/platform-tools/adb" -H 127.0.0.1 -P 22468 -s emulator-22470)
package=jp.ydog.kelpi.a02
mkdir -p "$root/fixture"
TMPDIR="$root/fixture" python3 docs/evidence/a02/fixture.py > "$root/fixture.jsonl" 2> "$root/fixture.stderr" &
pid=$!
cleanup() {
  "${adb[@]}" reverse --remove tcp:32170 >/dev/null 2>&1 || true
  "${adb[@]}" uninstall "$package" >/dev/null 2>&1 || true
  kill -TERM "$pid" 2>/dev/null || true
  wait "$pid" 2>/dev/null || true
}
trap cleanup EXIT
for ((i=0;i<200;i++)); do test -s "$root/fixture.jsonl" && break; kill -0 "$pid"; sleep .1; done
mapfile -t fields < <(python3 - "$root/fixture.jsonl" <<'PY'
import json,sys
with open(sys.argv[1]) as f: d=json.loads(f.readline())
for k in ('port','user','hostKey','changedHostKey','command','terminal','clientKey'): print(d[k])
PY
)
[[ ${#fields[@]} == 7 && ${fields[6]} == "$root/fixture/"* ]]
fixture=$(dirname "${fields[6]}")
"${adb[@]}" reverse tcp:32170 "tcp:${fields[0]}"
"${adb[@]}" install "$root/consumer/build/outputs/apk/debug/kelpi-a01-probe-debug.apk"
for phase in generated imported; do
"${adb[@]}" shell run-as "$package" rm -f files/client.pub files/operator-ready
"${adb[@]}" shell am instrument -w -r -e source "$phase" -e phase trusted -e host 127.0.0.1 -e port 32170 -e user "${fields[1]}" -e hostKey "${fields[2]}" -e changedHostKey "${fields[3]}" -e command "${fields[4]}" -e terminal "${fields[5]}" "$package/.ProbeInstrumentation" > "$root/result.log" 2>&1 &
probe=$!
for ((i=0;i<200;i++)); do
  if "${adb[@]}" shell run-as "$package" test -s files/client.pub 2>/dev/null; then break; fi
  kill -0 "$probe" || { wait "$probe" || true; exit 1; }
  sleep .1
done
"${adb[@]}" exec-out run-as "$package" cat files/client.pub > "$root/client.pub"
ssh-keygen -lf "$root/client.pub" >/dev/null
cp "$root/client.pub" "$fixture/authorized_keys"
"${adb[@]}" shell run-as "$package" touch files/operator-ready
wait "$probe"
grep -Fx 'INSTRUMENTATION_RESULT: result=A02_TRUSTED_PASS' "$root/result.log"
grep -Fx 'INSTRUMENTATION_CODE: -1' "$root/result.log"
[[ $(grep -c 'Starting session: forced-command' "$fixture/sshd.log") == $([[ $phase == generated ]] && echo 1 || echo 2) ]]
printf '%s key authenticated and terminal.list returned the fixture terminal.\n' "$phase"
done
