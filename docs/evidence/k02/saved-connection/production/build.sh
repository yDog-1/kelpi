#!/usr/bin/env bash
set -euo pipefail

mode=commit
if [[ ${1:-} == --development ]]; then
    mode=development
    shift
fi
if [[ $# != 3 ]]; then
    echo 'Usage: build.sh [--development] APP_WORKTREE PINNED_MAVEN OUTPUT_DIRECTORY' >&2
    exit 2
fi
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
: "${ANDROID_HOME:?Set ANDROID_HOME to a licensed Android SDK with platform and build-tools 36}"
app=$(cd "$1" && pwd -P)
[[ ! -L $2 ]]
maven=$(cd "$2" && pwd -P)
mkdir -p "$3"
out=$(cd "$3" && pwd -P)
here=$(cd "$(dirname "$0")" && pwd -P)
work=$(mktemp -d "${TMPDIR:-/tmp}/kelpi-k02-production.XXXXXXXX")
source_tree="$work/source"
cleanup() {
    if [[ -f "$source_tree/.git" ]]; then
        git -C "$app" worktree remove --force "$source_tree" || return 1
    fi
    rmdir "$work"
}
trap cleanup EXIT

revision=$(git -C "$app" rev-parse --verify HEAD)
git -C "$app" worktree add --detach "$source_tree" "$revision"
cd "$source_tree"
cp -R "$maven" .herdr-maven
scripts/publish-herdr-kt.sh --check
if [[ $mode == development ]]; then
    echo "Development snapshot of $revision; not production-head evidence" >&2
    cp "$app/app/build.gradle.kts" "$app/app/gradle.lockfile" app/
    rm -rf app/src/main
    cp -R "$app/app/src/main" app/src/main
fi
# Add a self-targeting test runner to a disposable package, not to the app checkout.
overlay=app/src/debug
mkdir -p "$overlay/kotlin/jp/ydog/kelpi/k02"
cp "$here/ProbeInstrumentation.kt" "$overlay/kotlin/jp/ydog/kelpi/k02/"
cp "$here/AndroidManifest.xml" "$overlay/AndroidManifest.xml"
printf '\nandroid.buildTypes.getByName("debug").applicationIdSuffix = ".k02"\n' >> app/build.gradle.kts
args=()
if [[ -n ${AAPT2_OVERRIDE:-} ]]; then args+=("-Pandroid.aapt2FromMavenOverride=$AAPT2_OVERRIDE"); fi
export ANDROID_SDK_ROOT="$ANDROID_HOME"
./gradlew --no-daemon --max-workers=2 "${args[@]}" \
    :app:verifyAndroidArtifact :app:verifySavedSshCrypto :app:assembleDebug

apk="k02-${mode}-debug.apk"
cp app/build/outputs/apk/debug/app-debug.apk "$out/$apk"
(cd "$out" && sha256sum "$apk")
printf 'App source: %s (%s)\n' "$revision" "$mode"
mapfile -t receipt < .herdr-maven/.kelpi-sdk-pin
printf 'SDK base: %s\n' "${receipt[0]}"
if [[ ${#receipt[@]} == 3 ]]; then
    printf 'SDK patch SHA-256: %s\n' "${receipt[1]}"
fi
printf 'SDK publication SHA-256: %s\nAPK: %s/%s\n' "${receipt[-1]}" "$out" "$apk"
