#!/usr/bin/env bash
set -euo pipefail
source_repo=${1:?Pass a herdr-kt Git repository containing the pinned commit}
root=$(cd "$(dirname "$0")/.." && pwd)
sha=d1cf92ff2b9772fce7d30c1bd3422b0246be2e44
repository="$root/.herdr-maven"
finish_publication() {
    python3 - "$repository" "$sha" "$@" <<'PY'
import fcntl
import hashlib
from pathlib import Path
import sys

repository, sha, *staged = sys.argv[1:]
repository = Path(repository)
pin_name = '.kelpi-sdk-pin'
invalid = f"Invalid {repository} publication. Move it aside and rerun scripts/publish-herdr-kt.sh."

def pin_contents(root):
    digest = hashlib.sha256()
    for path in sorted(root.rglob('*'), key=lambda p: p.relative_to(root).as_posix()):
        if path.is_symlink():
            sys.exit(invalid)
        if path.is_file() and path.name != pin_name:
            digest.update(path.relative_to(root).as_posix().encode() + b'\0')
            digest.update(path.read_bytes())
            digest.update(b'\0')
    return f"{sha}\n{digest.hexdigest()}\n".encode()

with (repository.parent / '.herdr-publish.lock').open('a') as lock:
    fcntl.flock(lock, fcntl.LOCK_EX)
    if repository.exists() or repository.is_symlink():
        pin = repository / pin_name
        if (repository.is_symlink() or not pin.is_file() or pin.is_symlink()
                or pin.read_bytes().splitlines() != pin_contents(repository).splitlines()):
            sys.exit(invalid)
        print(f"Reusing herdr-kt {sha} in .herdr-maven")
    elif staged:
        stage = Path(staged[0])
        (stage / pin_name).write_bytes(pin_contents(stage))
        stage.rename(repository)
        print(f"Published herdr-kt {sha} to .herdr-maven")
    else:
        sys.exit(3)
PY
}

if finish_publication; then
    exit 0
else
    status=$?
    if [[ $status != 3 ]]; then
        exit "$status"
    fi
fi
work=$(mktemp -d "$root/.herdr-publish.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir "$work/sdk" "$work/maven"
git -C "$source_repo" archive "$sha" | tar -x -C "$work/sdk"
(cd "$work/sdk" && ./gradlew --no-daemon -Pandroid=true -PreleaseRepository="$work/maven" publishAllPublicationsToReleaseTestRepository)
finish_publication "$work/maven"
