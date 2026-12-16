#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../../.." && pwd)
core=$(command -v herdr-core)
[ "$("$core" --version)" = 'hc 0.1.23' ]
python3 - "$root/.herdr-maven" <<'PY'
import hashlib, pathlib, sys
r = pathlib.Path(sys.argv[1]); pin = r / '.kelpi-sdk-pin'
assert r.is_dir() and not r.is_symlink() and pin.is_file() and not pin.is_symlink()
h = hashlib.sha256()
for p in sorted(r.rglob('*'), key=lambda x: x.relative_to(r).as_posix()):
    assert not p.is_symlink()
    if p.is_file() and p != pin:
        h.update(p.relative_to(r).as_posix().encode() + b'\0' + p.read_bytes() + b'\0')
assert pin.read_text().splitlines() == ['d1cf92ff2b9772fce7d30c1bd3422b0246be2e44', h.hexdigest()], 'SDK publication pin or digest mismatch'
print('PASS published SDK pin and repository digest')
PY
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
cp "$root/app/src/main/java/jp/ydog/kelpi/session/TerminalAttachment.kt" "$root/app/src/main/java/jp/ydog/kelpi/session/Session.kt" "$work/consumer/src/main/kotlin/"
cp "$root/app/src/main/kotlin/jp/ydog/kelpi/transport/HostTrustFailure.kt" "$work/consumer/src/main/kotlin/"
export HOME="$work/home" XDG_RUNTIME_DIR="$work/run" XDG_STATE_HOME="$work/state" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache" XDG_DATA_HOME="$work/data" HC_SESSION=s04 HERDR_CORE_EXECUTABLE="$core"
"$root/gradlew" --no-daemon -p "$work/consumer" -PsdkRepository="$root/.herdr-maven" probe
