#!/usr/bin/env bash
set -euo pipefail
proof=$(cd "$(dirname "$0")" && pwd)
root=$(git -C "$proof" rev-parse --show-toplevel)
source "$proof/../private-core.sh"
bundle=${1:?path to the pinned JVM bundle required}
manifest_sha=${2:?SHA-256 of the bundle manifest required}
archive=${3:?path to the official Core v0.1.23 Linux x86-64 archive required}
shift 3
: "${JAVA_HOME:?set JDK 17 JAVA_HOME}"
: "${GRADLE_USER_HOME:?set a private Gradle user home}"

scratch=$(mktemp -d /tmp/k163.XXXXXX)
trap 'rm -rf -- "$scratch"' EXIT
prepare_private_core "$scratch" "$archive"

"$root/gradlew" "$@" -p "$proof" --no-daemon --rerun-tasks \
    -PmonitoringBundle="$(realpath "$bundle")" -PmonitoringManifestSha256="$manifest_sha" \
    -PmonitoringInstallDir="$scratch/dist" test installDist
runner="$scratch/dist/bin/kelpi-monitoring-proof"
[[ -x "$runner" ]]

run_private_core "$scratch" 45 "$runner"
