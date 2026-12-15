#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME to an installed, licensed SDK with platform 36 and build-tools 36.0.0}"
: "${JAVA_HOME:?Set JAVA_HOME to a JDK; the SDK build needs JDK 17 toolchain}"
source_repo=${1:?Pass a local herdr-kt git repository containing the pinned commit}
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/kelpi-a01.XXXXXXXX")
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
if [[ -n ${AAPT2_OVERRIDE:-} ]]; then
    args+=("-Pandroid.aapt2FromMavenOverride=$AAPT2_OVERRIDE")
fi
if "$work/sdk/gradlew" --no-daemon -PprobeRepository="$work/maven" -PprobeMinSdk=24 "${args[@]}" processDebugMainManifest > "$work/min24.log" 2>&1; then
    echo 'ERROR: minSdk 24 unexpectedly passed' >&2
    exit 1
fi
if ! grep -F 'uses-sdk:minSdkVersion 24 cannot be smaller than version 26 declared in library [jp.ydog.herdr-kt:herdr-kt-android:0.1.0-SNAPSHOT]' "$work/min24.log"; then
    cat "$work/min24.log" >&2
    exit 1
fi
echo 'Expected manifest rejection at minSdk 24 confirmed.'
"$work/sdk/gradlew" --no-daemon -PprobeRepository="$work/maven" "${args[@]}" verifyAndroidArtifact assembleDebug
test -s build/outputs/apk/debug/kelpi-a01-probe-debug.apk
printf '\nA01 APK assembled successfully in the disposable directory.\n'
