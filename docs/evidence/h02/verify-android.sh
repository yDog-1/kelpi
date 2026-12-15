#!/usr/bin/env bash
set -euo pipefail

serial=${1:-}
if [[ ! $serial =~ ^emulator-[0-9]+$ ]]; then
    echo 'Usage: bash docs/evidence/h02/verify-android.sh emulator-PORT [Gradle options]' >&2
    exit 2
fi
shift
adb=("${ANDROID_HOME:?Set ANDROID_HOME}/platform-tools/adb" -s "$serial")
[[ $("${adb[@]}" shell getprop ro.kernel.qemu) == 1 ]]
[[ $("${adb[@]}" shell getprop sys.boot_completed) == 1 ]]

project=$(cd -- "$(dirname -- "$0")/../../.." && pwd)
scratch=$(mktemp -d)
printf 'H02 probe project and logs: %s\n' "$scratch"
mkdir -p "$scratch/src/main/java/probe" "$scratch/src/main/java/jp/ydog/kelpi/history"
cp "$project/docs/evidence/h02/ProbeActivity.kt" "$scratch/src/main/java/probe/"
cp "$project"/app/src/main/java/jp/ydog/kelpi/history/*.kt "$scratch/src/main/java/jp/ydog/kelpi/history/"
cat > "$scratch/settings.gradle.kts" <<'EOF'
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "h02-probe"
EOF
cat > "$scratch/build.gradle.kts" <<'EOF'
plugins { id("com.android.application") version "9.2.0" }
android {
    namespace = "probe"
    compileSdk = 36
    defaultConfig {
        applicationId = "probe.h02"
        minSdk = 26
        targetSdk = 36
    }
}
dependencies { implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0") }
EOF
cat > "$scratch/src/main/AndroidManifest.xml" <<'EOF'
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application>
        <activity android:name="probe.ProbeActivity" android:exported="true" />
    </application>
</manifest>
EOF
"$project/gradlew" -p "$scratch" assembleDebug "$@" | tee "$scratch/build.log"
"${adb[@]}" install -r "$scratch/build/outputs/apk/debug/h02-probe-debug.apk"
"${adb[@]}" shell am start -W -S -n probe.h02/probe.ProbeActivity
pid=$("${adb[@]}" shell pidof probe.h02)
"${adb[@]}" logcat -d --pid="$pid" -s H02PROBE:I '*:S' | tee "$scratch/probe.log"
grep -q 'H02PROBE: PASS$' "$scratch/probe.log"
