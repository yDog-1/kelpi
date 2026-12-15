#!/usr/bin/env bash
set -euo pipefail
# Start and clean only the AVD and ADB server provisioned for this K02 probe.
root=${K02_WORK:?Set K02_WORK to a private directory containing avd, user, and home}
sdk=${ANDROID_HOME:?Set ANDROID_HOME}
port=22568
console=22570
serial=emulator-$console
export ANDROID_HOME=$sdk ANDROID_AVD_HOME="$root/avd" ANDROID_USER_HOME="$root/user" HOME="$root/home"
export ADB_MDNS_AUTO_CONNECT=0 ANDROID_ADB_SERVER_PORT=$port
unset ADB_SERVER_SOCKET
adb=("$sdk/platform-tools/adb" -H 127.0.0.1 -P "$port")
if ss -ltnH | awk '{print $4}' | grep -E ":($port|$console|$((console+1)))$"; then
    echo 'K02 private port already in use' >&2
    exit 1
fi
"$sdk/platform-tools/adb" -P "$port" --one-device kelpi-k02-no-usb start-server
export ADB_SERVER_SOCKET=tcp:127.0.0.1:$port
cleanup() {
    if [[ -n ${emu:-} ]]; then
        kill -TERM "$emu" 2>/dev/null || true
        wait "$emu" 2>/dev/null || true
    fi
    "${adb[@]}" kill-server >/dev/null 2>&1 || true
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
"$sdk/emulator/emulator" -avd k02saved -ports "$console,$((console+1))" -read-only -no-snapshot -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-metrics > "$root/emulator.log" 2>&1 &
emu=$!
timeout 120 "${adb[@]}" -s "$serial" wait-for-device
export ANDROID_SERIAL=$serial
python3 - "$sdk/platform-tools/adb" "$port" "$serial" <<'PY'
import subprocess, sys, time
adb, port, serial = sys.argv[1:]
args = [adb, '-H', '127.0.0.1', '-P', port]
end = time.monotonic() + 120
while time.monotonic() < end:
    devices = subprocess.check_output([*args, 'devices'], text=True, timeout=10).splitlines()
    assert [line.split() for line in devices[1:] if line.strip()] == [[serial, 'device']], devices
    try:
        boot = subprocess.check_output([*args, '-s', serial, 'shell', 'getprop', 'sys.boot_completed'], text=True, timeout=10).strip()
        if boot == '1':
            break
    except (subprocess.TimeoutExpired, subprocess.CalledProcessError):
        pass
    time.sleep(0.5)
else:
    raise SystemExit('Android boot timeout')
print(f'Private emulator ready: ADB port {port}, serial {serial}')
PY
"${adb[@]}" -s "$serial" shell wm dismiss-keyguard
"$@"
