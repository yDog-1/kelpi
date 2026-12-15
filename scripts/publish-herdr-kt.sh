#!/usr/bin/env bash
set -euo pipefail
source_repo=${1:?Pass a herdr-kt Git repository containing the pinned commit}
root=$(cd "$(dirname "$0")/.." && pwd)
sha=d1cf92ff2b9772fce7d30c1bd3422b0246be2e44
repository="$root/.herdr-maven"
if [[ -e "$repository" || -L "$repository" ]]; then
    if [[ -L "$repository" || ! -f "$repository/.kelpi-sdk-pin" ]] ||
       [[ $(head -n 1 "$repository/.kelpi-sdk-pin") != "$sha" ]]; then
        echo "Refusing to replace an unrecognized $repository" >&2
        exit 1
    fi
fi
work=$(mktemp -d "$root/.herdr-publish.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir "$work/sdk" "$work/maven"
git -C "$source_repo" archive "$sha" | tar -x -C "$work/sdk"
(cd "$work/sdk" && ./gradlew --no-daemon -Pandroid=true -PreleaseRepository="$work/maven" publishAllPublicationsToReleaseTestRepository)
python3 - "$work/maven" "$sha" <<'PY'
import hashlib
import pathlib
import sys

root = pathlib.Path(sys.argv[1])
digest = hashlib.sha256()
for path in sorted((p for p in root.rglob('*') if p.is_file()), key=lambda p: p.relative_to(root).as_posix()):
    digest.update(path.relative_to(root).as_posix().encode() + b'\0')
    digest.update(path.read_bytes())
    digest.update(b'\0')
(root / '.kelpi-sdk-pin').write_text(sys.argv[2] + '\n' + digest.hexdigest() + '\n')
PY
if [[ -e "$repository" ]]; then
    mv "$repository" "$work/previous"
fi
if ! mv "$work/maven" "$repository"; then
    if [[ -d "$work/previous" ]]; then
        mv "$work/previous" "$repository"
    fi
    exit 1
fi
printf 'Published herdr-kt %s to .herdr-maven\n' "$sha"
