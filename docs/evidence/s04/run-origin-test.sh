#!/usr/bin/env bash
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 21}"
: "${ADB:?Set ADB to the platform-tools adb binary}"
: "${ANDROID_ADB_SERVER_PORT:?Set the private ADB server port}"
: "${ANDROID_SERIAL:?Set the private emulator serial}"
: "${AAPT2:?Set AAPT2 to a working Android build-tools aapt2}"
: "${BASELINE_SOURCE:?Set BASELINE_SOURCE to the unmodified pinned checkout}"
if [[ ! "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ || ! "$ANDROID_ADB_SERVER_PORT" =~ ^[0-9]{1,5}$ ]] ||
   (( 10#$ANDROID_ADB_SERVER_PORT < 1 || 10#$ANDROID_ADB_SERVER_PORT > 65535 || 10#$ANDROID_ADB_SERVER_PORT == 5037 )); then
    printf '%s\n' 'Use an emulator serial and a nondefault private ADB server port.' >&2
    exit 2
fi
adb=("$ADB" -P "$ANDROID_ADB_SERVER_PORT" -s "$ANDROID_SERIAL")
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/kelpi-s04-replay.XXXXXXXX")
echo "Replay directory: $work"
echo '927ded31bd8cce6677b554950b35e2105afd8f7cd9eed29b0b7b8cbc74dc28bf  '"$here/connectbot-origin-close.patch" | sha256sum -c -
git clone --quiet --no-hardlinks "$BASELINE_SOURCE" "$work/source"
cd "$work/source"
git checkout --quiet e3f4bdc3b3b5563fee54b0eca4b50d0e611bfd07
git apply "$here/connectbot-origin-close.patch"
python3 - lib/build.gradle.kts <<'PY'
import pathlib
p = pathlib.Path('lib/build.gradle.kts')
s = p.read_text().replace('androidx.test.runner.AndroidJUnitRunner', 'android.test.InstrumentationTestRunner')
s = s.replace('    namespace = "org.connectbot.terminal"', '    useLibrary("android.test.runner")\n    useLibrary("android.test.base")\n    namespace = "org.connectbot.terminal"')
p.write_text(s)
PY
mkdir -p lib/src/androidTest/java/org/connectbot/terminal
cp "$here/OriginLifecycleTest.kt" lib/src/androidTest/java/org/connectbot/terminal/
cp "$here/AndroidManifest.xml" lib/src/androidTest/AndroidManifest.xml
export ANDROID_SDK_ROOT="$ANDROID_HOME" PATH="$JAVA_HOME/bin:$PATH"
./gradlew :lib:assembleDebug :lib:assembleDebugAndroidTest --no-daemon "-Pandroid.aapt2FromMavenOverride=$AAPT2"
"${adb[@]}" wait-for-device
test_package=org.connectbot.terminal.test
installed_packages=$("${adb[@]}" shell pm list packages "$test_package" | tr -d '\r')
if grep -Fxq "package:$test_package" <<< "$installed_packages"; then
    printf '%s\n' 'The test package is already installed. Use a clean private emulator.' >&2
    exit 2
fi
"${adb[@]}" install lib/build/outputs/apk/androidTest/debug/lib-debug-androidTest.apk
trap '"${adb[@]}" uninstall "$test_package"' EXIT
"${adb[@]}" shell am instrument -w -r -e class org.connectbot.terminal.OriginLifecycleTest "$test_package/android.test.InstrumentationTestRunner" | tee "$work/instrumentation.log"
grep -q 'OK (5 tests)' "$work/instrumentation.log"
