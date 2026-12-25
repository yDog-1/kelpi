#!/usr/bin/env bash
set -euo pipefail
proof=$(cd "$(dirname "$0")" && pwd)
source "$proof/sdk.properties"
sdk=${1:?path to a local herdr-kt Git repository required}
bundle=${2:?absolute path to a new bundle directory required}
shift 2
[[ "$bundle" = /* && ! -e "$bundle" && ! -L "$bundle" ]]
: "${GRADLE_USER_HOME:?set a private Gradle user home}"
[[ $(git -C "$sdk" rev-parse "$SDK_REVISION^{commit}") == "$SDK_REVISION" ]]
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
git -C "$sdk" archive "$SDK_REVISION" | tar -x -C "$scratch"
ANDROID_RELEASE_SMOKE=false bash "$scratch/scripts/release/verify-maven.sh" \
    build "$bundle" "$SDK_VERSION" --no-daemon "$@"
sha256sum "$bundle/manifest.json"
