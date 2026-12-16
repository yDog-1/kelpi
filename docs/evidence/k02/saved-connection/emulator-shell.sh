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
if ! listeners=$(timeout 10 ss -ltnH); then
    echo 'Cannot inspect private ports' >&2
    exit 1
fi
if printf '%s\n' "$listeners" | awk '{print $4}' | grep -E ":($port|$console|$((console+1)))$"; then
    echo 'K02 private port already in use' >&2
    exit 1
fi
cleanup() {
    if [[ -n ${emu:-} ]]; then
        kill -TERM "$emu" 2>/dev/null || true
        ( sleep 5; kill -KILL "$emu" 2>/dev/null || true ) &
        watchdog=$!
        wait "$emu" 2>/dev/null || true
        kill "$watchdog" 2>/dev/null || true
        wait "$watchdog" 2>/dev/null || true
    fi
    if [[ -n ${adb_pid:-} ]]; then
        kill -TERM "$adb_pid" 2>/dev/null || true
        ( sleep 5; kill -KILL "$adb_pid" 2>/dev/null || true ) &
        watchdog=$!
        wait "$adb_pid" 2>/dev/null || true
        kill "$watchdog" 2>/dev/null || true
        wait "$watchdog" 2>/dev/null || true
    fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
"$sdk/platform-tools/adb" -L "tcp:$port" --one-device kelpi-k02-no-usb server nodaemon >"$root/adb.log" 2>&1 &
adb_pid=$!
export ADB_SERVER_SOCKET=tcp:127.0.0.1:$port K02_PRIVATE_ADB_PID=$adb_pid
wait_for_owned_ports() {
    local pid=$1 owner=$2 listeners i
    shift 2
    for ((i=0; i<100; i++)); do
        kill -0 "$pid" 2>/dev/null || { echo "$owner exited" >&2; return 1; }
        if ! listeners=$(timeout 10 ss -ltnpH); then
            echo 'Cannot inspect private ports' >&2; return 1
        fi
        if printf '%s\n' "$listeners" | awk -v ports="$*" -v owner="pid=$pid," '
            BEGIN { count = split(ports, expected, " ") }
            {
                for (i = 1; i <= count; i++) {
                    port = expected[i]
                    if ($4 !~ (":" port "$")) continue
                    if (($4 != "127.0.0.1:" port && $4 != "[::1]:" port) || !index($0, owner)) invalid = 1
                    if ($4 == "127.0.0.1:" port && !ready[port]++) found++
                }
            }
            END { exit !(found == count && !invalid) }
        '; then return 0; fi
        sleep 0.1
    done
    echo "$owner did not bind its loopback ports" >&2
    return 1
}
# Verify listeners before an ADB client can start another server or contact a competing emulator.
wait_for_owned_ports "$adb_pid" 'Private ADB server' "$port"
"$sdk/emulator/emulator" -avd k02saved -ports "$console,$((console+1))" -read-only -no-snapshot -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -no-metrics > "$root/emulator.log" 2>&1 &
emu=$!
wait_for_owned_ports "$emu" 'Private emulator' "$console" "$((console+1))"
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
timeout 10 "${adb[@]}" -s "$serial" shell wm dismiss-keyguard
"$@"
