#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME to an SDK with platform 36, NDK and CMake}"
: "${JDK17:?Set JDK17 to the JDK 17 directory}"
: "${JDK21:?Set JDK21 to the JDK 21 directory}"
: "${AAPT2:?Set AAPT2 to the working Android build-tools 36 aapt2}"
: "${CONNECTBOT_SOURCE:?Set CONNECTBOT_SOURCE to a Git repository containing the pinned termlib source}"
: "${HERDR_KT_SOURCE:?Set HERDR_KT_SOURCE to a Git repository containing the pinned herdr-kt source}"
: "${ANDROID_ADB_SERVER_PORT:?Set ANDROID_ADB_SERVER_PORT to a private ADB server port}"
: "${ANDROID_SERIAL:?Set ANDROID_SERIAL to the private emulator serial}"
: "${S04_AVD:?Set S04_AVD to the private AVD name, starting with s04view}"
output=$(realpath -m "${1:?Pass a new evidence directory outside this repository}")
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
case "$output/" in "$root/"*) echo 'Use an output directory outside the repository.' >&2; exit 2;; esac
[[ ! -e "$output" ]]
work=$(mktemp -d "${TMPDIR:-/tmp}/kelpi-s04-view-build.XXXXXXXX")
printf 'Build directory: %s\n' "$work"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PYTHONDONTWRITEBYTECODE=1
args=(--no-daemon "-Pandroid.aapt2FromMavenOverride=$AAPT2")
if [[ ${GRADLE_OFFLINE:-0} == 1 ]]; then args+=(--offline); fi

patch="$here/../s04/connectbot-origin-close.patch"
patch_sha=927ded31bd8cce6677b554950b35e2105afd8f7cd9eed29b0b7b8cbc74dc28bf
printf '%s  %s\n' "$patch_sha" "$patch" | sha256sum -c -
engine=e3f4bdc3b3b5563fee54b0eca4b50d0e611bfd07
patched=9cf4d2ec32657516dcf74d0ca00b71f3fb17a59f
native=7cb3c6a528ad091c01135123a93830b41c4d6b94
termlib="$work/termlib"
git clone --quiet --no-checkout --no-hardlinks "$CONNECTBOT_SOURCE" "$termlib"
git -C "$termlib" -c advice.detachedHead=false checkout --quiet "$engine"
git -C "$termlib" apply --index "$patch"
[[ $(git -C "$termlib" write-tree) == "$patched" ]]
[[ $(git -C "$termlib" rev-parse "$patched:lib/src/main/cpp") == "$native" ]]
printf 'ConnectBot %s patched tree %s native tree %s\n' "$engine" "$patched" "$native"
(cd "$termlib" && env JAVA_HOME="$JDK21" PATH="$JDK21/bin:$PATH" ./gradlew "${args[@]}" :lib:assembleDebug)
aar="$termlib/lib/build/outputs/aar/lib-debug.aar"
sha256sum "$aar"

export JAVA_HOME="$JDK17" PATH="$JDK17/bin:$PATH"
bash "$root/scripts/publish-herdr-kt.sh" "$HERDR_KT_SOURCE"
consumer="$work/consumer"
cp -R "$here/consumer" "$consumer"
adapter=3c583062176321ad22fd6d9d112edab0d82da070
session=app/src/main/java/jp/ydog/kelpi/session
dest="$consumer/src/main/kotlin/jp/ydog/kelpi/session"
mkdir -p "$dest"
git -C "$root" show "$adapter:$session/Session.kt" > "$dest/Session.kt"
git -C "$root" show "$adapter:$session/TerminalAttachment.kt" > "$dest/TerminalAttachment.kt"
printf 'Terminal attachment source %s\n' "$adapter"

notices="$consumer/src/main/assets/notices"
mkdir -p "$notices"
cp "$here/../s04/CONNECTBOT-APACHE-2.0.txt" "$notices/CONNECTBOT-APACHE-2.0.txt"
cp "$termlib/lib/src/main/cpp/libvterm/LICENSE" "$notices/LIBVTERM-MIT.txt"
printf 'ConnectBot termlib, Copyright 2025 Kenny Root.\nPinned upstream %s with local output-origin and close patch %s.\n' \
    "$engine" "$patch_sha" > "$notices/CONNECTBOT-MODIFICATIONS.txt"
herdr=d1cf92ff2b9772fce7d30c1bd3422b0246be2e44
git -C "$HERDR_KT_SOURCE" show "$herdr:LICENSE" > "$notices/HERDR-KT-LICENSE.txt"
git -C "$HERDR_KT_SOURCE" show "$herdr:NOTICE" > "$notices/HERDR-KT-NOTICE.txt"
"$root/gradlew" -p "$consumer" "${args[@]}" "-PsdkRepository=$root/.herdr-maven" \
    "-PterminalAar=$aar" verifyAndroidArtifact testDebugUnitTest assembleDebug
apk="$consumer/build/outputs/apk/debug/s04-view-debug.apk"
sha256sum "$apk"
python3 "$here/drive.py" --apk "$apk" --output "$output" \
    --adb "$ANDROID_HOME/platform-tools/adb" --port "$ANDROID_ADB_SERVER_PORT" \
    --serial "$ANDROID_SERIAL" --avd "$S04_AVD"
