#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
exec python3 - "$root" "${1:?Pass a herdr-kt Git repository containing the pinned commit, or --check}" <<'PY'
import fcntl
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

root, source = sys.argv[1:]
root = Path(root).resolve()
sha = 'd1cf92ff2b9772fce7d30c1bd3422b0246be2e44'
patch_path = 'gradle/herdr-kt/0001-bound-ssh-open.patch'
repository = root / '.herdr-maven'
pin_name = '.kelpi-sdk-pin'
invalid = f"Invalid {repository} publication. Move it aside and rerun scripts/publish-herdr-kt.sh."


def run(directory, *command, **kwargs):
    env = {key: value for key, value in os.environ.items() if not key.startswith('GIT_')}
    return subprocess.run(command, cwd=directory, check=True, env=env, **kwargs)


def git(checkout, *args, **kwargs):
    return run(checkout, 'git', '--no-replace-objects', f'--git-dir={checkout / ".git"}',
               f'--work-tree={checkout}', *args, **kwargs)


def recipe():
    mismatch = f"{patch_path} must match the committed SDK recipe (HEAD)."
    local = root
    for component in Path(patch_path).parts:
        local /= component
        if local.is_symlink():
            sys.exit(mismatch)

    entry = git(root, 'ls-tree', 'HEAD', '--', patch_path, capture_output=True).stdout
    if entry:
        mode, kind, oid = entry.split(b'\t', 1)[0].split()
        if mode not in (b'100644', b'100755') or kind != b'blob':
            sys.exit(f"Expected a regular committed SDK patch at {patch_path}.")
        patch = git(root, 'cat-file', 'blob', oid.decode(), capture_output=True).stdout
        if local.is_file() and local.read_bytes() == patch:
            return patch
    elif not local.exists():
        return None
    sys.exit(mismatch)


def publication_digest(directory):
    digest = hashlib.sha256()
    for path in sorted(directory.rglob('*'), key=lambda p: p.relative_to(directory).as_posix()):
        if path.is_symlink():
            sys.exit(invalid)
        if path.is_file() and path != directory / pin_name:
            digest.update(path.relative_to(directory).as_posix().encode() + b'\0')
            digest.update(path.read_bytes())
            digest.update(b'\0')
    return digest.hexdigest()


patch = recipe()
patch_digest = 'none' if patch is None else hashlib.sha256(patch).hexdigest()


def finish_publication(stage=None):
    with (root / '.herdr-publish.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if recipe() != patch:
            sys.exit('The committed SDK recipe changed during publication. Rerun the publisher.')
        if repository.exists() or repository.is_symlink():
            pin = repository / pin_name
            if repository.is_symlink() or not pin.is_file() or pin.is_symlink():
                sys.exit(invalid)
            digest = publication_digest(repository)
            receipt = pin.read_bytes().splitlines()
            if (receipt != [line.encode() for line in (sha, patch_digest, digest)]
                    and not (patch is None and receipt == [sha.encode(), digest.encode()])):
                sys.exit(invalid)
            print(f"Validated herdr-kt {sha} (patch SHA-256: {patch_digest}) in .herdr-maven")
            return True
        if stage is not None:
            (stage / pin_name).write_text(f"{sha}\n{patch_digest}\n{publication_digest(stage)}\n")
            stage.rename(repository)
            print(f"Published herdr-kt {sha} (patch SHA-256: {patch_digest}) to .herdr-maven")
            return True
        return False


if finish_publication():
    sys.exit(0)
if source == '--check':
    sys.exit('Publish the pinned SDK first with scripts/publish-herdr-kt.sh /path/to/herdr-kt.')

with tempfile.TemporaryDirectory(prefix='.herdr-publish.', dir=root) as temp:
    work = Path(temp)
    sdk, maven = work / 'sdk', work / 'maven'
    sdk.mkdir()
    maven.mkdir()
    archive = work / 'sdk.tar'
    with archive.open('wb') as output:
        git(Path(source).resolve(), 'archive', sha, stdout=output)
    run(sdk, 'tar', '-xf', archive)
    if patch is not None:
        git(sdk, 'init', '--quiet', '--template=')
        git(sdk, '-c', 'core.autocrlf=false', 'add', '--force', '--all')
        git(sdk, '-c', 'core.autocrlf=false', '-c', 'apply.ignoreWhitespace=no',
            'apply', '--index', '--whitespace=nowarn', '-', input=patch)
        shutil.rmtree(sdk / '.git')
    run(sdk, './gradlew', '--no-daemon', '-Pandroid=true', f'-PreleaseRepository={maven}',
        'publishAllPublicationsToReleaseTestRepository')
    finish_publication(maven)
PY
