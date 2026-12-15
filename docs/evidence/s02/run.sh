#!/usr/bin/env bash
set -euo pipefail
repo=$(cd "$(dirname "$0")/../../.." && pwd)
"$repo/scripts/publish-herdr-kt.sh" "${1:?Pass a local herdr-kt Git repository}"
shift
if [ "$#" -eq 0 ]; then
    set -- complete lost-ack midstream mismatch collision mutation reattach peer-moved branch-return
fi
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
sources=("$repo/app/src/main/java/jp/ydog/kelpi/session/Session.kt" "$repo/app/src/main/kotlin/jp/ydog/kelpi/pi/PiSessionClient.kt")
sha256sum "${sources[@]}" > "$tmp/source-hashes"
cat > "$tmp/settings.gradle.kts" <<'EOF'
pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
rootProject.name = "s02-probe"
EOF
cat > "$tmp/build.gradle.kts" <<EOF
plugins { kotlin("jvm") version "2.4.21"; application }
repositories { maven { url = uri("$repo/.herdr-maven") }; mavenCentral() }
dependencies {
    implementation("jp.ydog.herdr-kt:herdr-kt-jvm:0.1.0-SNAPSHOT")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.9.0")
}
kotlin { jvmToolchain(17) }
sourceSets.main { kotlin.srcDirs("$repo/app/src/main/java/jp/ydog/kelpi/session", "$repo/app/src/main/kotlin/jp/ydog/kelpi/pi", "$repo/docs/evidence/s02") }
application { mainClass = "probe.AdapterProbeKt" }
EOF
"$repo/gradlew" -p "$tmp" --offline --no-daemon installDist
for mode in "$@"; do
    python3 "$repo/docs/evidence/s02/probe.py" --runner "$tmp/build/install/s02-probe/bin/s02-probe" --mode "$mode"
done
sha256sum -c "$tmp/source-hashes"
