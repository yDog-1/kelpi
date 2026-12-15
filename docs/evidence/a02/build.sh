#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME to a licensed Android SDK with platform and build-tools 36}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
source_repo=${1:?Pass a herdr-kt Git repository containing the pinned commit}
output=${2:?Pass an output directory outside this repository}
mkdir -p "$output"
output=$(cd "$output" && pwd)
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/kelpi-a02.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
sha=d1cf92ff2b9772fce7d30c1bd3422b0246be2e44
mkdir "$work/sdk" "$work/consumer" "$work/maven"
git -C "$source_repo" archive "$sha" | tar -x -C "$work/sdk"
cp -R "$here/consumer/." "$work/consumer/"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
cd "$work/sdk"
./gradlew --no-daemon -Pandroid=true -PreleaseRepository="$work/maven" publishAllPublicationsToReleaseTestRepository
cd "$work/consumer"
args=()
if [[ -n ${AAPT2_OVERRIDE:-} ]]; then args+=("-Pandroid.aapt2FromMavenOverride=$AAPT2_OVERRIDE"); fi
"$work/sdk/gradlew" --no-daemon -PprobeRepository="$work/maven" "${args[@]}" verifyAndroidArtifact assembleDebug
cp build/outputs/apk/debug/*-debug.apk "$output/a02-probe-debug.apk"
printf 'APK: %s/a02-probe-debug.apk\n' "$output"
