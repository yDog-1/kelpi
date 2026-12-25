#!/usr/bin/env bash
set -euo pipefail

: "${ANDROID_HOME:?Use a runner with a licensed Android SDK}"
: "${JAVA_HOME_21_X64:?Use a runner with JDK 21}"
: "${RUNNER_TEMP:?Set RUNNER_TEMP to the runner scratch directory}"
root=$(cd "$(dirname "$0")/.." && pwd)
source "$root/gradle/terminal-renderer.properties"

"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$ANDROID_HOME" \
    --install "platforms;android-36" "build-tools;36.0.0" "ndk;$ndk" "cmake;$cmake"
scratch=$(mktemp -d "$RUNNER_TEMP/kelpi-renderer.XXXXXXXX")
trap 'rm -rf -- "$scratch"' EXIT
git clone --no-checkout https://github.com/connectbot/termlib.git "$scratch/termlib"
JDK21="$JAVA_HOME_21_X64" "$root/scripts/bootstrap-terminal-renderer.sh" "$scratch/termlib" \
    --accept-android-sdk-license --allow-gradle-downloads --release
