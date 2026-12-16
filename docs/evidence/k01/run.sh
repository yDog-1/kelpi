#!/usr/bin/env bash
set -euo pipefail
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
source_repo=${1:?Pass a local herdr-kt repository containing the pinned commit}
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "$here/../../.." && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/kelpi-k01-build.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir "$work/sdk" "$work/maven" "$work/probe"
git -C "$source_repo" archive d1cf92ff2b9772fce7d30c1bd3422b0246be2e44 | tar -x -C "$work/sdk"
mkdir "$work/probe/consumer"
cp "$here/probe.py" "$work/probe/"
cp "$here/consumer/build.gradle.kts" "$here/consumer/settings.gradle.kts" "$work/probe/consumer/"
cp -R "$here/consumer/src" "$work/probe/consumer/"
"$work/sdk/gradlew" --no-daemon -p "$work/sdk" -PreleaseRepository="$work/maven" publishAllPublicationsToReleaseTestRepository
python3 "$work/probe/probe.py" "$work/sdk/gradlew" "$work/maven" "$repo/app/src/main/java/jp/ydog/kelpi/keys"
