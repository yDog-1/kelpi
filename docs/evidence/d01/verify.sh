#!/usr/bin/env bash
set -euo pipefail

fail() { printf '%s\n' "$*" >&2; exit 1; }
[[ $# == 0 ]] || fail 'Usage: docs/evidence/d01/verify.sh (runs the full replay)'
[[ ${ANDROID_SERIAL:-} =~ ^emulator-[1-9][0-9]{0,4}$ ]] &&
    (( ${ANDROID_SERIAL#emulator-} <= 65535 )) || fail 'Set ANDROID_SERIAL to emulator-<numeric console port>'
[[ ${ANDROID_ADB_SERVER_PORT:-} =~ ^[1-9][0-9]{0,4}$ ]] &&
    (( ANDROID_ADB_SERVER_PORT <= 65535 && ANDROID_ADB_SERVER_PORT != 5037 )) ||
    fail 'Set ANDROID_ADB_SERVER_PORT to a private port other than 5037'
: "${D01_AVD:?Set D01_AVD to the private AVD name}"

device=("${ADB:-adb}" -H 127.0.0.1 -P "$ANDROID_ADB_SERVER_PORT" -s "$ANDROID_SERIAL")
package=jp.ydog.kelpi.fixture
receiver=$package/jp.ydog.kelpi.persistence.DraftStoreVerifier
apk=app/build/outputs/apk/fixture/app-fixture.apk

matches_avd() {
    local reply
    reply=$("${device[@]}" emu avd name) &&
        [[ ${reply%%$'\n'*} == "$D01_AVD"$'\r' || ${reply%%$'\n'*} == "$D01_AVD" ]] &&
        [[ $("${device[@]}" shell getprop ro.kernel.qemu) == 1 ]]
}

package_path() {
    "${device[@]}" shell pm path --user 0 "$package"
}

user_state() {
    "${device[@]}" shell am get-started-user-state 0
}

matches_fixture() {
    local current_path
    matches_avd && current_path=$(package_path) && [[ $current_path == "$installed_path" ]]
}

cleanup() {
    local status=$?
    if [[ -n $tmp ]]; then rm -f "$tmp"; fi
    if ! matches_fixture; then
        fail 'Fixture identity could not be confirmed; leaving the package untouched. Discard the disposable AVD before retrying.'
    fi
    "${device[@]}" uninstall "$package" || fail 'Fixture uninstall failed; discard the disposable AVD before retrying.'
    local packages
    packages=$("${device[@]}" shell pm list packages -u "$package") || fail 'Could not verify fixture removal'
    [[ $'\n'${packages}$'\n' != *$'\n'"package:$package"$'\n'* ]] || fail 'Kelpi remains on the emulator after uninstall'
    printf 'Confirmed fixture removal\n'
    exit "$status"
}

broadcast() {
    local output
    if output=$("${device[@]}" shell am broadcast --user 0 -f 0x20 -n "$receiver" -a "jp.ydog.kelpi.d01.$1"); then
        printf '%s\n' "$output"
        [[ $output == *'Broadcast completed: result=42' ]] && return 0
    else
        printf '%s\n' "$output" >&2
    fi
    fail "D01 $1 did not pass (Android user 0: $(user_state 2>/dev/null || printf 'unavailable'))"
}

matches_avd || fail "Expected emulator $ANDROID_SERIAL to be the AVD $D01_AVD"
[[ $("${device[@]}" shell getprop ro.build.version.sdk) == 36 ]] || fail 'D01 replay requires an API 36 emulator'
[[ $("${device[@]}" shell getprop sys.boot_completed) == 1 ]] || fail 'Wait for Android to finish booting'
packages=$("${device[@]}" shell pm list packages -u "$package")
[[ $'\n'${packages}$'\n' != *$'\n'"package:$package"$'\n'* ]] || fail 'Refusing to seed: Kelpi is already installed or retained on this emulator'
[[ $(user_state) == RUNNING_UNLOCKED ]] || fail 'Unlock Android user 0 before replay'
[[ -f $apk ]] || fail "Build $apk before replay"

boot_before=$("${device[@]}" shell cat /proc/sys/kernel/random/boot_id)
[[ -n $boot_before ]] || fail 'Could not read the initial Android boot ID'
install_result=$("${device[@]}" shell -T pm install -R --user 0 --pkg "$package" -S "$(wc -c < "$apk")" < "$apk") || fail "$install_result"
[[ $install_result == Success ]] || fail "Fixture install did not report success: $install_result"
installed_path=$(package_path)
[[ $installed_path == package:/data/app/*/base.apk && $installed_path != *$'\n'* ]] ||
    fail 'Could not identify the fresh fixture install; discard the disposable AVD before retrying'

tmp=''
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
broadcast SEED
pid_before=$("${device[@]}" shell pidof "$package")
"${device[@]}" shell am force-stop --user 0 "$package"
broadcast CHECK
pid_after=$("${device[@]}" shell pidof "$package")
[[ $pid_before != "$pid_after" ]] || fail 'The app process did not restart'
printf 'Confirmed app process restart (%s -> %s)\n' "$pid_before" "$pid_after"

"${device[@]}" reboot
state=unavailable
for ((attempt = 0; attempt < 180; attempt++)); do
    if boot_after=$("${device[@]}" shell cat /proc/sys/kernel/random/boot_id 2>/dev/null) &&
        [[ -n $boot_after && $boot_after != "$boot_before" ]] &&
        [[ $("${device[@]}" shell getprop sys.boot_completed 2>/dev/null) == 1 ]]; then
        state=$(user_state 2>/dev/null) || state=unavailable
        [[ $state != RUNNING_UNLOCKED ]] || break
    fi
    sleep 1
done
(( attempt < 180 )) || fail "Timed out waiting for a new Android boot with user 0 unlocked (last user state: $state)"
matches_fixture || fail 'The fixture identity changed across reboot'
printf 'Confirmed Android reboot (%s -> %s) and user 0 unlock\n' "$boot_before" "$boot_after"
broadcast CHECK_CLEARED

tmp=$(mktemp)
"${device[@]}" exec-out run-as "$package" cat no_backup/settings-and-drafts.db > "$tmp"
python3 - "$tmp" <<'PY'
import sqlite3
import sys

with sqlite3.connect(f"file:{sys.argv[1]}?mode=ro", uri=True) as db:
    assert db.execute("select name from sqlite_master where type='table' order by name").fetchall() == [
        ('android_metadata',), ('drafts',), ('settings',)
    ]
    assert db.execute('select host, session, body from drafts order by host, session').fetchall() == [
        ('host-a', 'session-2', 'draft c'), ('host-b', 'session-1', 'draft b')
    ]
    assert db.execute('select name, value from settings').fetchall() == [('notification_disclosure', 'v2:content')]
print('Private database contains only the expected synthetic settings and drafts')
PY
