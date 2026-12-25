#!/usr/bin/env bash
set -euo pipefail

evidence=$(cd "$(dirname "$0")" && pwd)
source "$evidence/monitoring-proof/sdk.properties"
sdk=${1:?pass a local herdr-kt Git repository}
repository=${2:?pass the absolute path to a new Maven repository directory}
shift 2

if [[ "$repository" != /* || -e "$repository" || -L "$repository" ]]; then
    echo "Expected a new absolute Maven repository path: $repository" >&2
    exit 1
fi

scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
git --no-replace-objects -C "$sdk" archive "$SDK_REVISION" | tar -x -C "$scratch"

(
    cd "$scratch"
    ./gradlew "$@" -Pandroid=true -PreleaseVersion="$SDK_ANDROID_VERSION" \
        -PreleaseRepository="$repository" publishAndroidPublicationToReleaseTestRepository
)
printf 'Published Android SDK %s (%s) to %s\n' "$SDK_ANDROID_VERSION" "$SDK_REVISION" "$repository"
