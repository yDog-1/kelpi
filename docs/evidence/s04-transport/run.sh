#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../../.." && pwd)
core=$(command -v herdr-core)
[ "$("$core" --version)" = 'hc 0.1.23' ]
"$root/scripts/publish-herdr-kt.sh" --check
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$HOME/.gradle}"
work=$(mktemp -d /tmp/kelpi-s04.XXXXXXXX)
cleanup() {
  env HOME="$work/home" XDG_RUNTIME_DIR="$work/run" XDG_STATE_HOME="$work/state" XDG_CONFIG_HOME="$work/config" HC_SESSION=s04 "$core" server stop >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT
mkdir -p "$work"/{home,run,state,config,cache,data,consumer}
chmod 700 "$work/run"
cp -R "$root/docs/evidence/s04-transport/consumer/." "$work/consumer/"
session_sources="$root/app/src/main/java/jp/ydog/kelpi/session"
cp "$session_sources"/{TerminalAttachment,Session,SdkTerminalAttach}.kt "$work/consumer/src/main/kotlin/"
cp "$root/app/src/main/kotlin/jp/ydog/kelpi/transport/HostTrustFailure.kt" "$work/consumer/src/main/kotlin/"
export HOME="$work/home" XDG_RUNTIME_DIR="$work/run" XDG_STATE_HOME="$work/state" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache" XDG_DATA_HOME="$work/data" HC_SESSION=s04 HERDR_CORE_EXECUTABLE="$core"
"$root/gradlew" --no-daemon -p "$work/consumer" -PsdkRepository="$root/.herdr-maven" probe
