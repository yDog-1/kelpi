#!/usr/bin/env bash
set -euo pipefail
# Requires the repaired SDK, a private ADB server and its booted API 36 emulator.
: "${ANDROID_HOME:?Set ANDROID_HOME to the repaired scratch SDK}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 21}"
: "${ADB:?Set ADB to the platform-tools adb binary}"
: "${ANDROID_ADB_SERVER_PORT:?Set the private ADB server port}"
: "${ANDROID_SERIAL:?Set the private emulator serial}"
: "${AAPT2:?Set AAPT2 to a working Android build-tools aapt2}"
: "${BASELINE_SOURCE:?Set BASELINE_SOURCE to the unmodified pinned checkout}"
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/kelpi-s04-replay.XXXXXXXX")
echo "Replay directory: $work"
echo 'cdf3ffe5eb08ab68ef8fe466379c9039d6a4c17d513a3c28b3c918868351e227  '"$here/connectbot-origin-close.patch" | sha256sum -c -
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
"$ADB" -s "$ANDROID_SERIAL" wait-for-device
"$ADB" -s "$ANDROID_SERIAL" install -r lib/build/outputs/apk/androidTest/debug/lib-debug-androidTest.apk
"$ADB" -s "$ANDROID_SERIAL" shell am instrument -w -r -e class org.connectbot.terminal.OriginLifecycleTest org.connectbot.terminal.test/android.test.InstrumentationTestRunner | tee "$work/instrumentation.log"
grep -q 'OK (4 tests)' "$work/instrumentation.log"
