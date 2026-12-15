#!/usr/bin/env bash
set -euo pipefail

# Run with an exclusive private emulator lease. The namespace contains no host ADB.
if [[ ${N02_IN_NAMESPACE:-} != 1 ]]; then
    export N02_HOST_NETNS; N02_HOST_NETNS=$(readlink /proc/self/ns/net)
    export N02_IN_NAMESPACE=1
    exec unshare -Urn -- "$0" "$@"
fi
[[ $(readlink /proc/self/ns/net) != "$N02_HOST_NETNS" ]]
ip link set lo up
: "${ANDROID_HOME:?Set ANDROID_HOME to an SDK with platform-tools and build-tools 36.0.0}"
: "${N02_EMULATOR:?Set N02_EMULATOR to the emulator executable}"
: "${N02_SYSTEM_IMAGE:?Set N02_SYSTEM_IMAGE to the API 36 default x86_64 image directory}"
[[ $# == 1 && ! -e $1 ]] || { echo 'Pass a new output directory' >&2; exit 2; }
mkdir -p "$1"; root=$(cd "$1" && pwd)
repo=$(cd "$(dirname "$0")/../../.." && pwd)
adb=$ANDROID_HOME/platform-tools/adb
apk=$repo/app/build/outputs/apk/terminal/app-terminal.apk
python3 - "$ANDROID_HOME/build-tools/36.0.0/aapt" "$repo" <<'PY'
import subprocess, sys, zipfile
from pathlib import Path

aapt, repo = sys.argv[1], Path(sys.argv[2])
for variant, filename, expected in [
    ('debug', 'app-debug.apk', False),
    ('release', 'app-release-unsigned.apk', False),
    ('terminal', 'app-terminal.apk', True),
]:
    apk = repo / 'app/build/outputs/apk' / variant / filename
    manifest = subprocess.check_output([aapt, 'dump', 'xmltree', str(apk), 'AndroidManifest.xml'])
    with zipfile.ZipFile(apk) as archive:
        dex = b''.join(archive.read(name) for name in archive.namelist() if name.endswith('.dex'))
    for name in ('NotificationProbeActivity', 'ProbeActivity'):
        assert (f'jp.ydog.kelpi.s04view.{name}'.encode() in manifest) == expected, (apk, name, 'manifest')
        assert (f'jp/ydog/kelpi/s04view/{name}'.encode() in dex) == expected, (apk, name, 'dex')
    print(f'{variant}: verifier manifest and dex present={expected}', flush=True)
PY
port=20738; console=5690; serial=emulator-$console; name=n02private
export HOME=$root/home TMPDIR=$root/tmp ANDROID_USER_HOME=$root/home/.android ANDROID_AVD_HOME=$root/avd
export ANDROID_SDK_ROOT=$ANDROID_HOME ADB_SERVER_SOCKET=tcp:127.0.0.1:$port ANDROID_ADB_SERVER_PORT=$port
export ADB_USB=0 ADB_LOCAL_TRANSPORT_MAX_PORT=$((console+1))
unset ADB_VENDOR_KEYS ANDROID_SERIAL ANDROID_PREFS_ROOT ANDROID_SDK_HOME
mkdir -p "$ANDROID_USER_HOME" "$TMPDIR" "$ANDROID_AVD_HOME/$name.avd"
printf 'avd.ini.encoding=UTF-8\npath=%s/%s.avd\ntarget=android-36\n' "$ANDROID_AVD_HOME" "$name" > "$ANDROID_AVD_HOME/$name.ini"
printf 'AvdId=%s\navd.ini.displayname=%s\nimage.sysdir.1=%s/\nhw.device.name=pixel_2\nhw.cpu.arch=x86_64\nhw.ramSize=2048\nhw.lcd.width=1080\nhw.lcd.height=1920\nhw.lcd.density=420\nhw.gpu.enabled=yes\nhw.gpu.mode=swiftshader_indirect\ndisk.dataPartition.size=3G\n' "$name" "$name" "$N02_SYSTEM_IMAGE" > "$ANDROID_AVD_HOME/$name.avd/config.ini"
server=("$adb" -H 127.0.0.1 -P "$port"); guest=("${server[@]}" -s "$serial")
transport() {
    local output
    output=$(timeout 4 "${server[@]}" devices) || return $?
    printf '%s\n' "$output" | awk 'NR>1 && NF {print $1, $2}'
}
stop_owned() {
    local pid=$1
    kill -TERM "$pid" 2>/dev/null || true
    for ((i=0; i<30; i++)); do kill -0 "$pid" 2>/dev/null || break; sleep .2; done
    if kill -0 "$pid" 2>/dev/null; then kill -KILL "$pid" 2>/dev/null || true; fi
    wait "$pid" 2>/dev/null || true
    ! kill -0 "$pid" 2>/dev/null
}
cleanup() {
    local rc=$? bad=0 listeners matching
    trap - EXIT TERM INT
    if [[ -n ${emupid:-} ]]; then
        if stop_owned "$emupid"; then echo "Stopped owned emulator $emupid"; else echo "Failed to stop owned emulator $emupid" >&2; bad=1; fi
    fi
    if [[ -n ${adbpid:-} ]]; then
        if stop_owned "$adbpid"; then echo "Stopped owned ADB $adbpid"; else echo "Failed to stop owned ADB $adbpid" >&2; bad=1; fi
    fi
    if ! listeners=$(ss -Hltn); then
        echo 'Cleanup listener query failed' >&2
        bad=1
    elif ! matching=$(awk -v pattern=":($port|$console|$((console+1)))$" '$4 ~ pattern {print $4}' <<< "$listeners"); then
        echo 'Cleanup listener scan failed' >&2
        bad=1
    elif [[ -n $matching ]]; then
        echo 'Cleanup found an owned port still listening' >&2
        bad=1
    fi
    if (( bad == 0 )); then echo 'Cleanup listener check=0'; else echo 'Cleanup failed' >&2; fi
    (( rc != 0 )) || rc=$bad
    exit "$rc"
}
trap cleanup EXIT
trap 'exit 124' TERM INT
"$adb" -L "tcp:$port" nodaemon server > "$root/adb.log" 2>&1 & adbpid=$!
for ((i=0; i<40; i++)); do
    kill -0 "$adbpid"
    listeners=$(ss -Hltn)
    matching=$(awk -v address="127.0.0.1:$port" '$4 == address {print $4}' <<< "$listeners")
    if [[ -n $matching ]]; then break; fi
    sleep .2
done
listeners=$(ss -Hltn)
matching=$(awk -v address="127.0.0.1:$port" '$4 == address {print $4}' <<< "$listeners")
[[ -n $matching ]]
devices=$(transport)
test -z "$devices"
"$N02_EMULATOR" -avd "$name" -port "$console" -wipe-data -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -no-metrics > "$root/emulator.log" 2>&1 & emupid=$!
echo "Network namespace $(readlink /proc/self/ns/net), owned ADB $adbpid, emulator $emupid"
deadline=$((SECONDS+180)); boot=''
while (( SECONDS < deadline )); do
    kill -0 "$emupid"
    devices=$(transport)
    case "$devices" in
        ''|"$serial offline") ;;
        "$serial device") boot=$(timeout 4 "${guest[@]}" shell getprop sys.boot_completed | tr -d '\r' || true); [[ $boot != 1 ]] || break ;;
        *) echo "Unexpected ADB transports: $devices" >&2; exit 1 ;;
    esac
    sleep 1
done
test "$boot" = 1
identity=$(timeout 4 "${guest[@]}" emu avd name | tr -d '\r')
test "$identity" = "$name"$'\nOK'
api=$("${guest[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
qemu=$("${guest[@]}" shell getprop ro.kernel.qemu | tr -d '\r')
test "$api:$qemu" = 36:1
echo "Private AVD $name API=$api qemu=$qemu"
sha256sum "$apk"
packages=$("${guest[@]}" shell pm list packages -u jp.ydog.kelpi.s04view)
packages=${packages//$'\r'/}
test -z "$packages"
"${guest[@]}" install -R "$apk"
"${guest[@]}" logcat -c
"${guest[@]}" shell am start -W -n jp.ydog.kelpi.s04view/jp.ydog.kelpi.s04view.NotificationProbeActivity
for ((i=0; i<60; i++)); do
    "${guest[@]}" logcat -d -s N02Probe:I '*:S' > "$root/probe.log"
    grep -q 'N02Probe: DONE' "$root/probe.log" && break
    sleep 1
done
if ! grep -q 'N02Probe: DONE' "$root/probe.log"; then
    "${guest[@]}" logcat -d > "$root/full-logcat.log" || true
    echo "Probe did not finish; see $root/probe.log and full-logcat.log" >&2
    exit 1
fi
grep 'N02Probe:' "$root/probe.log"
python3 - "$root/probe.log" <<'PY'
import sys

expected = [
    'ordinary: none', 'bel: bell', 'bel-twice: bell,bell',
    'osc9-bel: none', 'osc9-st: none', 'osc777: none', 'osc99: none',
    'title-bel: none', 'progress: progress', 'hyperlink: none',
    'malformed: none', 'control: none', 'split-prefix: none',
    'split-suffix: none', 'close-pending: none', 'DONE',
]
with open(sys.argv[1], encoding='utf-8') as log:
    actual = [line.split('N02Probe: ', 1)[1].strip() for line in log if 'N02Probe: ' in line]
if actual != expected:
    raise SystemExit(f'Unexpected callback trace: {actual!r}')
print('PASS callback trace')
PY
"${guest[@]}" uninstall jp.ydog.kelpi.s04view
