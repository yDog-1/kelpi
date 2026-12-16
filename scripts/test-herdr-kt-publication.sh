#!/usr/bin/env bash
set -euo pipefail
source_repo=$(cd "${1:?Pass a herdr-kt Git repository containing the pinned commit}" && pwd)
root=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/kelpi"
git -C "$root" archive HEAD | tar -x -C "$work/kelpi"
cd "$work/kelpi"
patch=gradle/herdr-kt/0001-bound-ssh-open.patch
rm -f "$patch"
git init -q --template=
commit() {
    git add -A
    git -c core.hooksPath=/dev/null -c user.name=Fixture -c user.email=fixture@example.invalid commit -qm "$1"
}
commit 'Unpatched fixture checkout'
unpatched_head=$(git rev-parse HEAD)
git clone -q . "$work/foreign"
git worktree add -q --detach "$work/linked"
cd "$work/linked"

base=d1cf92ff2b9772fce7d30c1bd3422b0246be2e44
publish() { scripts/publish-herdr-kt.sh "$source_repo"; }
verify() { ./gradlew --no-daemon --max-workers=2 :app:verifyAndroidArtifact; }
recipe_error='must match the committed SDK recipe'
failures=0
reject() {
    local message=$1
    shift
    if "$@" >"$work/rejection.log" 2>&1 || ! grep -Fq "$message" "$work/rejection.log"; then
        python3 -c 'import sys; print(open(sys.argv[1]).read())' "$work/rejection.log"
        printf 'Expected %s to fail with: %s\n' "$*" "$message" >&2
        exit 1
    fi
}
regression_reject() {
    local scenario=$1
    shift
    if ! (reject "$recipe_error" "$@"); then
        printf 'FAIL: %s\n' "$scenario" >&2
        failures=$((failures + 1))
    fi
}

git clone -q --shared --no-checkout "$source_repo" "$work/sdk"
empty_tree=$(git -C "$work/sdk" mktree </dev/null)
replacement=$(git -C "$work/sdk" -c user.name=Fixture -c user.email=fixture@example.invalid commit-tree "$empty_tree" -m 'SDK without build files')
git -C "$work/sdk" replace "$base" "$replacement"
if ! scripts/publish-herdr-kt.sh "$work/sdk" >"$work/archive.log" 2>&1; then
    printf 'FAIL: publisher did not archive the original SDK base with a local replacement installed\n' >&2
    python3 -c 'import sys; print(open(sys.argv[1]).read())' "$work/archive.log"
    failures=$((failures + 1))
    publish
fi
verify
receipt=.herdr-maven/.kelpi-sdk-pin
python3 - "$receipt" <<'PY'
from pathlib import Path
import sys
path = Path(sys.argv[1])
base, patch, digest = path.read_text().splitlines()
assert patch == 'none'
path.write_text(f'{base}\n{digest}\n')
PY
scripts/publish-herdr-kt.sh --check
verify

mkdir -p "$(dirname "$patch")"
marker=src/commonMain/kotlin/KelpiPublicationProbe.kt
printf 'diff --git a/%s b/%s\nnew file mode 100644\n--- /dev/null\n+++ b/%s\n@@ -0,0 +1 @@\n+public object KelpiPublicationProbe\n' \
    "$marker" "$marker" "$marker" >"$patch"
reject "$recipe_error" publish
reject "$recipe_error" verify
commit 'Add harmless publication marker'
mv "$patch" "$work/patch"
GIT_DIR="$work/foreign/.git" regression_reject 'publisher accepted a stale recipe under foreign GIT_DIR' publish
GIT_DIR="$work/foreign/.git" regression_reject 'Gradle accepted a stale recipe under foreign GIT_DIR' verify
git replace HEAD "$unpatched_head"
regression_reject 'publisher trusted a replacement for recipe HEAD' publish
regression_reject 'Gradle trusted a replacement for recipe HEAD' verify
git replace -d HEAD >/dev/null
mv "$work/patch" "$patch"
reject 'Invalid ' publish
reject 'Invalid .herdr-maven publication' verify
mv .herdr-maven "$work/unpatched"

publish
scripts/publish-herdr-kt.sh --check
verify
python3 - "$receipt" "$patch" <<'PY'
import hashlib
import io
from pathlib import Path
import sys
import zipfile

receipt, patch = map(Path, sys.argv[1:])
base, digest, publication = receipt.read_text().splitlines()
assert base == 'd1cf92ff2b9772fce7d30c1bd3422b0246be2e44'
assert digest == hashlib.sha256(patch.read_bytes()).hexdigest()
files = {
    path.relative_to(receipt.parent).as_posix(): path
    for path in receipt.parent.rglob('*') if path.is_file() and path != receipt
}
actual = hashlib.sha256()
for name, path in sorted(files.items()):
    actual.update(name.encode() + b'\0' + path.read_bytes() + b'\0')
assert publication == actual.hexdigest()
coordinate = receipt.parent / 'jp/ydog/herdr-kt/herdr-kt-android/0.1.0-SNAPSHOT'
with zipfile.ZipFile(next(coordinate.glob('herdr-kt-android-*.aar'))) as aar:
    with zipfile.ZipFile(io.BytesIO(aar.read('classes.jar'))) as classes:
        assert 'KelpiPublicationProbe.class' in classes.namelist()
PY

patch_dir=$(dirname "$patch")
mv "$patch_dir" "$work/patch-dir"
ln -s "$work/patch-dir" "$patch_dir"
regression_reject 'publisher accepted an exact-bytes patch through a symlinked parent' publish
regression_reject 'Gradle accepted an exact-bytes patch through a symlinked parent' verify
rm "$patch_dir"
mv "$work/patch-dir" "$patch_dir"

# A new patch with the same SDK version and base must not reuse the old publication.
printf '\n' >>"$patch"
reject 'must match the committed SDK recipe' publish
reject 'must match the committed SDK recipe' verify
commit 'Change the recipe bytes'
reject 'Invalid ' publish
reject 'Invalid .herdr-maven publication' verify
mv .herdr-maven "$work/patched"

printf 'diff --git a/build.gradle.kts b/build.gradle.kts\n--- a/build.gradle.kts\n+++ b/build.gradle.kts\n@@ -1 +1 @@\n-no matching source line\n+cannot apply\n' >"$patch"
commit 'Use an inapplicable Git patch'
reject 'patch does not apply' publish
test ! -e .herdr-maven
test "$failures" -eq 0
printf 'PASS: SDK archive, recipe, linked worktree, and publication verification\n'
