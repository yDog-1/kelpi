#!/usr/bin/env bash
set -euo pipefail

port=${K02_ADB_SERVER_PORT:-}
serial=${ANDROID_SERIAL:-}
emulator_pid=${K02_EMULATOR_PID:-}
server_pid=${K02_ADB_SERVER_PID:-}
[[ $port =~ ^[1-9][0-9]{0,4}$ ]] && (( port >= 1024 && port <= 65535 && port != 5037 )) || { echo 'Invalid private ADB port' >&2; exit 1; }
[[ $serial =~ ^emulator-[0-9]+$ ]] || { echo 'Explicit emulator serial required' >&2; exit 1; }
[[ $emulator_pid =~ ^[1-9][0-9]*$ && -r /proc/$emulator_pid/ns/net ]] || { echo 'Explicit emulator process PID required' >&2; exit 1; }
self_ns=$(readlink /proc/self/ns/net)
emulator_ns=$(readlink "/proc/$emulator_pid/ns/net")
[[ -n $self_ns && $self_ns == "$emulator_ns" ]] || { echo 'Guard and emulator must share the network namespace' >&2; exit 1; }
init_ns=$(readlink /proc/1/ns/net)
[[ -n $init_ns && $self_ns != "$init_ns" ]] || { echo 'A private network namespace is required' >&2; exit 1; }
[[ $server_pid =~ ^[1-9][0-9]*$ ]] || { echo 'Explicit ADB server PID required' >&2; exit 1; }
python3 "$(dirname "${BASH_SOURCE[0]}")/check-server.py" "$server_pid" "$port"
echo "network namespace: $self_ns, emulator PID: $emulator_pid"
links=$(ip -j link show)
[[ -n $links ]] || { echo 'Empty network namespace query' >&2; exit 1; }
python3 -c 'import json,sys; links=json.load(sys.stdin); names=[x["ifname"] for x in links]; print("network namespace links:", names); sys.exit(0 if names == ["lo"] else 1)' <<< "$links"
adb_cmd=(adb -H 127.0.0.1 -P "$port" -s "$serial")
devices=$("${adb_cmd[@]}" devices)
devices=${devices//$'\r'/}
[[ $devices == $'List of devices attached\n'"$serial"$'\tdevice' ]] || { echo 'Private ADB server must have exactly the leased device' >&2; exit 1; }
qemu=$("${adb_cmd[@]}" shell getprop ro.kernel.qemu)
qemu=${qemu//$'\r'/}
[[ $qemu == 1 ]] || { echo 'Not an emulator' >&2; exit 1; }
transports=$("${adb_cmd[@]}" shell bmgr list transports)
transports=${transports//$'\r'/}
printf '%s\n' "$transports"
[[ $(grep -Ec '^[[:space:]]*\*' <<< "$transports" || :) == 1 ]] || { echo 'Cannot identify selected transport' >&2; exit 1; }
grep -Eq '^[[:space:]]*\*[[:space:]]*com\.android\.localtransport/\.LocalTransport[[:space:]]*$' <<< "$transports" || { echo 'LocalTransport is not selected' >&2; exit 1; }
echo 'GUARD_PASS: loopback-only namespace and selected LocalTransport'
