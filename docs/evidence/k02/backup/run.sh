#!/usr/bin/env bash
set -euo pipefail

[[ $# == 1 && -f $1 ]] || { echo "Usage: $0 path/to/fixture.apk" >&2; exit 2; }
apk=$1
dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
package=jp.ydog.kelpi.k02backup
component=$package/.BackupFixture
aapt=${ANDROID_HOME:?Set ANDROID_HOME to the validated Android SDK}/build-tools/36.0.0/aapt
if ! badging=$("$aapt" dump badging "$apk"); then
    echo 'Cannot inspect fixture APK' >&2
    exit 1
fi
if ! python3 -c 'import re,sys
lines = [line for line in sys.stdin.read().splitlines() if line.startswith("package:")]
sys.exit(0 if len(lines) == 1 and re.match(r"^package: name=\x27jp\.ydog\.kelpi\.k02backup\x27(?: |$)", lines[0]) else 1)' <<< "$badging"; then
    echo 'APK package does not match the fixture' >&2
    exit 1
fi
nonce=$(python3 -c 'import secrets; print(secrets.token_hex(16))')
guard() { "$dir/guard.sh"; }
a=(adb -H 127.0.0.1 -P "${K02_ADB_SERVER_PORT:-}" -s "${ANDROID_SERIAL:-}")
check_phase() {
    local phase=$1 marker=$2 output
    output=$("${a[@]}" shell am instrument -w -r -e phase "$phase" -e nonce "$nonce" "$component")
    output=${output//$'\r'/}
    printf '%s\n' "$output"
    grep -qx "$marker" <<< "$output"
    grep -qx 'INSTRUMENTATION_CODE: -1' <<< "$output"
}

guard
if ! installed=$("${a[@]}" shell pm list packages "$package" 2>&1); then
    echo "Package preflight failed: $installed" >&2
    exit 1
fi
installed=${installed//$'\r'/}
if [[ -n $installed ]]; then
    echo "Package preflight did not confirm absence: $installed" >&2
    exit 1
fi
install_fixture() {
    local output
    if ! output=$("${a[@]}" install "$apk"); then
        echo 'Install unconfirmed; fixture state may require manual cleanup on the leased AVD' >&2
        return 1
    fi
    output=${output//$'\r'/}
    printf '%s\n' "$output"
    if [[ $output != Success && $output != $'Performing Streamed Install\nSuccess' ]]; then
        echo 'Install unconfirmed; fixture state may require manual cleanup on the leased AVD' >&2
        return 1
    fi
}
install_fixture
owned=1
uninstall_fixture() {
    local output
    output=$("${a[@]}" uninstall "$package") || return 1
    output=${output//$'\r'/}
    printf '%s\n' "$output"
    [[ $output == Success ]]
}
cleanup() {
    local status=$?
    trap - EXIT
    if (( owned )); then
        if ! guard; then
            echo 'Fixture package cleanup skipped: guard failed' >&2
            if (( status == 0 )); then status=1; fi
        elif ! uninstall_fixture; then
            echo 'Fixture package cleanup failed' >&2
            if (( status == 0 )); then status=1; fi
        else
            echo 'Fixture package cleanup succeeded'
            if (( status == 0 )); then echo PROOF_PASS; fi
        fi
    fi
    exit "$status"
}
trap cleanup EXIT
check_phase seed SEED_PASS
guard
enabled=$("${a[@]}" shell bmgr enable true)
enabled=${enabled//$'\r'/}
printf '%s\n' "$enabled"
grep -qx 'Backup Manager now enabled' <<< "$enabled"
guard
backup=$("${a[@]}" shell bmgr backupnow "$package")
backup=${backup//$'\r'/}
printf '%s\n' "$backup"
[[ $(grep -c '^Package jp\.ydog\.kelpi\.k02backup with result:' <<< "$backup" || :) == 1 ]]
grep -qx 'Package jp\.ydog\.kelpi\.k02backup with result: Success' <<< "$backup"
[[ $(grep -c '^Backup finished with result:' <<< "$backup" || :) == 1 ]]
grep -qx 'Backup finished with result: Success' <<< "$backup"
guard
sets=$("${a[@]}" shell bmgr list sets)
sets=${sets//$'\r'/}
printf '%s\n' "$sets"
# A disposable LocalTransport must report exactly one actual restore set.
token=$(printf '%s\n' "$sets" | python3 -c 'import re,sys
lines = [line for line in sys.stdin.read().splitlines() if line.strip()]
if len(lines) != 1:
    sys.exit("Expected exactly one restore set")
m = re.fullmatch(r"\s*([0-9a-fA-F]+)\s*:\s*Local disk image\s*", lines[0])
if not m:
    sys.exit("Invalid LocalTransport restore set")
print(m.group(1))')
guard
auto=$("${a[@]}" shell bmgr autorestore false)
auto=${auto//$'\r'/}
printf '%s\n' "$auto"
grep -qx 'Auto restore is now disabled for user 0' <<< "$auto"
guard
uninstall_fixture
owned=0
install_fixture
owned=1
check_phase fresh FRESH_PASS
guard
restore=$("${a[@]}" shell bmgr restore "$token" "$package")
restore=${restore//$'\r'/}
printf '%s\n' "$restore"
[[ $(grep -c '^restoreFinished: 0$' <<< "$restore" || :) == 1 ]]
[[ $(grep -c '^restoreFinished:' <<< "$restore" || :) == 1 ]]
check_phase verify RESTORE_PASS
