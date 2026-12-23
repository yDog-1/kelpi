#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME to a licensed Android SDK with platform and build-tools 36}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
source_repo=${1:?Pass a herdr-kt Git repository containing the pinned commit}
output=${2:?Pass an output directory outside this repository}
mkdir -p "$output"
output=$(cd "$output" && pwd)
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/kelpi-k02.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
sha=90bac349bc95746df337260f455c619e88978e26
printf 'Using standalone evidence SDK %s (not the app SDK recipe)\n' "$sha"
mkdir "$work/sdk" "$work/consumer" "$work/maven"
git -C "$source_repo" archive "$sha" | tar -x -C "$work/sdk"
cp -R "$here/consumer/." "$work/consumer/"
app_sources="$here/../../../../app/src/main/kotlin/jp/ydog/kelpi"
consumer_sources="$work/consumer/src/main/java/jp/ydog/kelpi"
mkdir -p "$consumer_sources/hoststorage" "$consumer_sources/host"
cp "$app_sources/hoststorage/HostProfileStore.kt" "$consumer_sources/hoststorage/"
cp "$app_sources/host/StructuredTerminalAddress.kt" "$consumer_sources/host/"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
cd "$work/sdk"
./gradlew --no-daemon --max-workers=2 -Pandroid=true -PreleaseRepository="$work/maven" publishAllPublicationsToReleaseTestRepository
cd "$work/consumer"
args=()
if [[ -n ${AAPT2_OVERRIDE:-} ]]; then args+=("-Pandroid.aapt2FromMavenOverride=$AAPT2_OVERRIDE"); fi
"$work/sdk/gradlew" --no-daemon --max-workers=2 -PprobeRepository="$work/maven" "${args[@]}" verifyAndroidArtifact assembleDebug
cp build/outputs/apk/debug/*-debug.apk "$output/k02-probe-debug.apk"
printf 'APK: %s/k02-probe-debug.apk\n' "$output"
