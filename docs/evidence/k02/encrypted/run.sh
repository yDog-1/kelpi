#!/usr/bin/env bash
set -euo pipefail
umask 077
root=$(dirname "$(realpath "$0")")
sdk=${ANDROID_HOME:?Set ANDROID_HOME}
adb=("$sdk/platform-tools/adb" -H 127.0.0.1 -P 21968 -s emulator-21970)
package=jp.ydog.kelpi.a02
port=32170
mapfile -t fields < <(python3 - "$root/fixture.jsonl" <<'PY'
import json, sys
with open(sys.argv[1]) as f:
    fixture = json.loads(f.readline())
for name in ('port', 'user', 'hostKey', 'changedHostKey', 'command', 'terminal', 'pid'):
    print(fixture[name])
PY
)
[[ ${#fields[@]} == 7 ]]
[[ ${fields[4]} == "$root/fixture/"* ]]
[[ ${fields[6]} == $(<"$root/fixture.pid") ]]
log=$(dirname "${fields[4]}")/sshd.log
apk="$root/consumer/build/outputs/apk/debug/kelpi-a01-probe-debug.apk"
test -f "$apk"
cleanup() {
    "${adb[@]}" reverse --remove "tcp:$port" || true
    "${adb[@]}" uninstall "$package" || true
    cp "$log" "$root/sshd.log"
    kill -TERM "${fields[6]}" || true
}
trap cleanup EXIT
api=$("${adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
abi=$("${adb[@]}" shell getprop ro.product.cpu.abi | tr -d '\r')
printf 'API %s, ABI %s\n' "$api" "$abi"
[[ $api == 36 && $abi == x86_64 ]]
"${adb[@]}" reverse "tcp:$port" "tcp:${fields[0]}"
"${adb[@]}" reverse --list
"${adb[@]}" install -r "$apk"
read -r correct < "$root/synthetic-passphrase"

command_count() { grep -c 'Starting session: forced-command' "$log" || true; }
probe() {
    local phase=$1 passphrase=$2 expected=$3 expectation=$4
    local before after actual expected_hash attempt status=0
    before=$(command_count)
    "${adb[@]}" exec-in run-as "$package" sh -c \
      'mkdir -p files; umask 077; cat > files/client_key' < "$root/client.encrypted.pk8" || return 1
    expected_hash=$(sha256sum "$root/client.encrypted.pk8" | cut -d' ' -f1)
    for ((attempt=0; attempt<50; attempt++)); do
        actual=$("${adb[@]}" shell run-as "$package" sha256sum files/client_key 2>/dev/null) || actual=
        [[ ${actual%% *} == "$expected_hash" ]] && break
        sleep 0.1
    done
    if [[ ${actual%% *} != "$expected_hash" ]]; then
        echo "Phase $phase: failed to stage exact encrypted fixture file"
        return 1
    fi
    "${adb[@]}" shell am instrument -w -r \
      -e phase "$phase" -e host 127.0.0.1 -e port "$port" -e user "${fields[1]}" \
      -e hostKey "${fields[2]}" -e changedHostKey "${fields[3]}" -e command "${fields[4]}" \
      -e terminal "${fields[5]}" -e testPassphrase "$passphrase" "$package/.ProbeInstrumentation" \
      | tee "$root/$phase.log" || status=1
    after=$(command_count)
    echo "Phase $phase fixture remote commands: $((after-before))"
    [[ $((after-before)) == "$expectation" ]] || status=1
    grep -Fxq "INSTRUMENTATION_RESULT: result=$expected" "$root/$phase.log" || status=1
    grep -Fxq 'INSTRUMENTATION_CODE: -1' "$root/$phase.log" || status=1
    "${adb[@]}" shell run-as "$package" test ! -e files/client_key || status=1
    return "$status"
}

result=0
probe trusted "$correct" A02_TRUSTED_PASS 1 || result=1
probe wrong wrong-synthetic-passphrase A02_WRONG_PASS 0 || result=1
kill -USR1 "${fields[6]}"
for ((i=0; i<100; i++)); do
    grep -Fq '"event": "hostKeyRotated"' "$root/fixture.jsonl" && break
    sleep 0.1
done
rotation=$(python3 -c 'import json,sys; print([json.loads(l)["port"] for l in open(sys.argv[1]) if json.loads(l).get("event")=="hostKeyRotated"][0])' "$root/fixture.jsonl")
[[ $rotation == "${fields[0]}" ]]
echo 'Fixture host key rotated at same port'
probe changed "$correct" A02_CHANGED_PASS 0 || result=1
exit "$result"
