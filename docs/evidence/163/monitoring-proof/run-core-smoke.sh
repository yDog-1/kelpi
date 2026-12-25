#!/usr/bin/env bash
set -euo pipefail
proof=$(cd "$(dirname "$0")" && pwd)
root=$(git -C "$proof" rev-parse --show-toplevel)
bundle=${1:?path to the pinned JVM bundle required}
manifest_sha=${2:?SHA-256 of the bundle manifest required}
archive=${3:?path to the official Core v0.1.23 Linux x86-64 archive required}
shift 3
: "${JAVA_HOME:?set JDK 17 JAVA_HOME}"
: "${GRADLE_USER_HOME:?set a private Gradle user home}"
if [[ $(uname -sm) != 'Linux x86_64' ]] || ! command -v unshare >/dev/null ||
    ! unshare --user --map-root-user --net --pid --fork --kill-child --mount --mount-proc \
        python3 -c 'import os; os.close(os.pidfd_open(1))'; then
    echo 'SKIP: private user, network, PID and mount namespaces and pidfd support are required.' >&2
    exit 77
fi
scratch=$(mktemp -d /tmp/k163.XXXXXX)
trap 'rm -rf -- "$scratch"' EXIT
cp -- "$archive" "$scratch/core.tar.gz"
core_sha=c2779a183d8dae5183e08a3492b7fcb24e95d5da26386428365a884a9c02066d
printf '%s  %s\n' "$core_sha" "$scratch/core.tar.gz" | sha256sum --check
printf 'Verified Core v0.1.23 archive SHA-256: %s\n' "$core_sha"
tar -xOzf "$scratch/core.tar.gz" herdr-core > "$scratch/hc"
chmod 700 "$scratch/hc"

"$root/gradlew" "$@" -p "$proof" --no-daemon --rerun-tasks \
    -PmonitoringBundle="$(realpath "$bundle")" -PmonitoringManifestSha256="$manifest_sha" \
    -PmonitoringInstallDir="$scratch/dist" test installDist
runner="$scratch/dist/bin/kelpi-monitoring-proof"
[[ -x "$runner" ]]

mkdir -m 700 "$scratch"/{home,run,state,config,data,cache,tmp}
parent_net=$(readlink /proc/self/ns/net)
timeout --kill-after=5 70 unshare --user --map-root-user --net --pid --fork --kill-child --mount --mount-proc \
    env -i PATH="$PATH" LANG=C JAVA_HOME="$JAVA_HOME" HOME="$scratch/home" TMPDIR="$scratch/tmp" \
    XDG_RUNTIME_DIR="$scratch/run" XDG_STATE_HOME="$scratch/state" XDG_CONFIG_HOME="$scratch/config" \
    XDG_DATA_HOME="$scratch/data" XDG_CACHE_HOME="$scratch/cache" HC_SESSION="${scratch##*/}" \
    python3 - "$parent_net" "$scratch/hc" "$runner" "$(command -v sleep)" <<'PY'
import json
import os
import select
import subprocess
import sys

parent_net, core, runner, sleep = sys.argv[1:]
if os.getpid() != 1 or os.readlink('/proc/self/ns/net') == parent_net:
    raise SystemExit('Refusing to start a Core outside the private PID and network namespaces')
os.chdir(os.environ['TMPDIR'])


def command(*args):
    return subprocess.check_output([core, *args], text=True, timeout=5).strip()


if command('--version') != 'hc 0.1.23':
    raise SystemExit('Unexpected Core version')
pidfd = None
try:
    started = json.loads(command('server', 'start'))
    pid = started['pid']
    if type(pid) is not int or pid <= 1:
        raise RuntimeError(f'Invalid owned Core PID: {pid}')
    pidfd = os.pidfd_open(pid)
    if json.loads(command('server', 'status'))['pid'] != pid or select.select([pidfd], [], [], 0)[0]:
        raise RuntimeError('Core PID changed or exited before the smoke')
    print(f'Owned Core PID in private namespace: {pid}', flush=True)
    subprocess.run([runner, core, sleep], timeout=45, check=True)
finally:
    try:
        still_running = pidfd is not None and not select.select([pidfd], [], [], 0)[0]
        stopped = json.loads(command('server', 'stop'))
        if stopped.get('stopped') is not True:
            raise RuntimeError(f'Core did not confirm stop: {stopped}')
        if not still_running or not select.select([pidfd], [], [], 5)[0]:
            raise RuntimeError('Could not witness the owned Core PID exit after stop')
        print(f'Core confirmed stopped:true; owned Core PID {pid} exited', flush=True)
    finally:
        if pidfd is not None:
            os.close(pidfd)
PY
