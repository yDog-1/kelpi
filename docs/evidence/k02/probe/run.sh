#!/usr/bin/env bash
set -euo pipefail

port=${K02_ADB_SERVER_PORT:-}
serial=${ANDROID_SERIAL:-}
if [[ ! $port =~ ^[1-9][0-9]{0,4}$ ]] || (( port < 1024 || port > 65535 || port == 5037 )); then
    echo 'Set K02_ADB_SERVER_PORT to a private ADB server port other than 5037.' >&2
    exit 2
fi
if [[ ! $serial =~ ^emulator-[0-9]+$ ]]; then
    echo 'Set ANDROID_SERIAL to an explicit disposable emulator serial.' >&2
    exit 2
fi
for option in "$@"; do
    case "$option" in
        --offline|-Pandroid.aapt2FromMavenOverride=*) ;;
        *) echo "Unsupported probe option: $option" >&2; exit 2 ;;
    esac
done

android=(adb -H 127.0.0.1 -P "$port" -s "$serial")
if [[ $("${android[@]}" shell getprop ro.kernel.qemu | tr -d '\r') != 1 ]]; then
    echo 'The selected target is not an Android emulator.' >&2
    exit 2
fi

probe=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
root=$(cd -- "$probe/../../../.." && pwd)
"$root/gradlew" --project-dir "$probe" :assembleDebug "$@"
"${android[@]}" install -r "$probe/build/outputs/apk/debug/kelpi-k02-probe-debug.apk"
result=$("${android[@]}" shell am instrument -w -r jp.ydog.kelpi.k02probe/.StorageProbe)
printf '%s\n' "$result"
grep -qx 'INSTRUMENTATION_CODE: -1' <<< "$result"
