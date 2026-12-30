"""One-shot Linux helper. The fixed SSH command receives one JSON line on stdin."""

import base64
import errno
import fcntl
import hashlib
import json
import os
import re
import secrets
import select
import stat
import sys
from typing import NamedTuple, Optional
import urllib.parse
import urllib.request

BRIDGE = 'kelpi-bridge.ts'
BASELINE = frozenset(('identity', 'prompt-v4', 'status'))
MARKER = 'user.kelpi.pi-release'
LOADER_MARKER = 'user.kelpi.pi-loader-v1'
LIMIT = 1024 * 1024
LOADER_LIMIT = 2 * LIMIT
UID = os.geteuid()
DIR_FLAGS = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
TAG = r'v(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})'
RELEASE = rf'https://github\.com/yDog-1/kelpi/releases/download/({TAG})/kelpi-bridge-\1\.ts'

# This frozen reader is shared by the installer and the generated loader. A slot
# is an atomic, immutable publication: its version, marker and bytes agree before
# it is visible. Slots do not have a Pi-discoverable suffix.
SLOT_READER = r'''
import hashlib, os, re, stat, sys

SLOT_PREFIX = '.kelpi-release-'
MANUAL_RELEASE_NAME = re.compile(r'kelpi-bridge-v[0-9]+\.[0-9]+\.[0-9]+\.ts')
SLOT_NAME = re.compile(r'\.kelpi-release-(v(?:0|[1-9][0-9]{0,8})(?:\.(?:0|[1-9][0-9]{0,8})){2})\.slot')
SLOT_LIMIT = 1024 * 1024


def slot_order(tag):
    return tuple(map(int, tag[1:].split('.')))


def slot_revision(info):
    return (info.st_dev, info.st_ino, info.st_size, info.st_ctime_ns, info.st_mtime_ns)


def slot_regular(info, limit=SLOT_LIMIT, links=1):
    return (stat.S_ISREG(info.st_mode) and info.st_uid == os.geteuid() and info.st_nlink == links
            and stat.S_IMODE(info.st_mode) == 0o600 and 0 < info.st_size <= limit)


def extension_names(fd):
    # Bound work even on a directory populated by another program.
    scan = os.open('.', os.O_RDONLY | os.O_DIRECTORY, dir_fd=fd)
    try:
        with os.scandir(scan) as entries:
            for count, entry in enumerate(entries, 1):
                if count > 4096:
                    raise ValueError('too many extension entries')
                yield entry.name
    finally:
        os.close(scan)


def slot_candidates(fd):
    return (name for name in extension_names(fd) if name.startswith(SLOT_PREFIX))


def has_manual_release(fd):
    return any(MANUAL_RELEASE_NAME.fullmatch(name) for name in extension_names(fd))


def read_slot(fd, name, installation):
    if not (match := SLOT_NAME.fullmatch(name)):
        raise ValueError('unknown managed slot name')
    tag = match[1]
    listed = os.stat(name, dir_fd=fd, follow_symlinks=False)
    if not slot_regular(listed):
        raise ValueError('unsafe managed slot')
    with os.fdopen(os.open(name, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW, dir_fd=fd), 'rb') as file:
        if slot_revision(os.fstat(file.fileno())) != slot_revision(listed):
            raise ValueError('slot changed')
        payload = file.read(SLOT_LIMIT + 1)
        marker = installation + ':' + tag + ':' + hashlib.sha256(payload).hexdigest()
        if (os.getxattr(file.fileno(), 'user.kelpi.pi-slot-v1') != marker.encode('ascii')
                or slot_revision(os.stat(name, dir_fd=fd, follow_symlinks=False)) != slot_revision(listed)):
            raise ValueError('unknown or changed slot')
        return slot_order(tag), slot_revision(listed), payload
'''
exec(SLOT_READER)

SLOT_LOAD = SLOT_READER + r'''
fd = os.open(sys.argv[1], os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW)
try:
    active = slot_order(sys.argv[2])
    payload = b''
    for name in slot_candidates(fd):
        try:
            version, _, data = read_slot(fd, name, sys.argv[3])
        except (OSError, ValueError):
            # Unmanaged entries are inert; do not interrupt a known-good bridge.
            continue
        if version > active:
            active, payload = version, data
    sys.stdout.buffer.write(payload)
finally:
    os.close(fd)
'''

LOADER_BODY = r'''
import { execFileSync } from 'node:child_process';
import { closeSync, constants, fstatSync, openSync, opendirSync, readSync, realpathSync, statSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import * as nodeModule from 'node:module';

const decoder = new TextDecoder('utf-8', { fatal: true });
const assetLimit = 1024 * 1024;

function transpile(source) {
    return globalThis.Bun
        ? new globalThis.Bun.Transpiler({ loader: 'ts' }).transformSync(source)
        : nodeModule.stripTypeScriptTypes(source);
}

function hasManualReleaseCandidate(directory, loaderPath) {
    // Writes refuse names alone. Startup must not suppress the verified bridge
    // for an interrupted copy. Parse candidate bytes, but leave execution to Pi.
    const loader = statSync(loaderPath);
    const entries = opendirSync(directory);
    let budget = 4 * assetLimit;
    try {
        for (let count = 0; count < 4096 && budget > 0; count++) {
            const entry = entries.readSync();
            if (!entry) break;
            if (!manualReleaseName.test(entry.name) || !(entry.isFile() || entry.isSymbolicLink())) continue;
            try {
                // Pi discovers symlinks to regular TS files as well as direct copies.
                const path = realpathSync(join(directory, entry.name));
                if (!statSync(path).isFile()) continue;
                const fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
                try {
                    const info = fstatSync(fd);
                    if (!info.isFile() || (info.dev === loader.dev && info.ino === loader.ino)) continue;
                    if (info.size <= 0 || info.size > assetLimit || info.size > budget) continue;
                    budget -= info.size;
                    const bytes = Buffer.alloc(info.size);
                    if (readSync(fd, bytes, 0, bytes.length, 0) !== bytes.length) continue;
                    const current = fstatSync(fd);
                    if (current.size !== info.size || current.ctimeMs !== info.ctimeMs) continue;
                    const source = decoder.decode(bytes);
                    if (!/^export\s+default\s+(?:async\s+)?function\b/m.test(source)) continue;
                    transpile(source);
                    return true;
                } finally {
                    closeSync(fd);
                }
            } catch {
                // Missing, unreadable, malformed or changed entries cannot win selection.
            }
        }
        return false;
    } finally {
        entries.closeSync();
    }
}

export default async function (pi) {
    const loaderPath = fileURLToPath(import.meta.url);
    const directory = dirname(loaderPath);
    if (hasManualReleaseCandidate(directory, loaderPath)) return;
    const update = execFileSync('python3', ['-I', '-c', slotReader, directory, seedTag, installation], {
        timeout: 3000, maxBuffer: assetLimit,
    });
    const bytes = update.length ? update : Buffer.from(seed, 'base64');
    // Load the verified bytes themselves, not a path that can change after the read.
    const js = transpile(decoder.decode(bytes));
    const entry = await import('data:text/javascript;base64,' + Buffer.from(js).toString('base64'));
    await entry.default(pi);
}
'''


def loader(tag, seed, installation):
    return (f'// Kelpi managed loader v1\nconst installation = {json.dumps(installation)};\n'
            f'const seedTag = {json.dumps(tag)};\n'
            f'const seed = {json.dumps(base64.b64encode(seed).decode("ascii"))};\n'
            f'const slotReader = {json.dumps(SLOT_LOAD)};\n'
            f'const manualReleaseName = new RegExp({json.dumps("^" + MANUAL_RELEASE_NAME.pattern + "$")});\n'
            + LOADER_BODY).encode('ascii')


def decode_loader(data):
    prefix = re.match(rb'// Kelpi managed loader v1\nconst installation = "([a-f0-9]{32})";\n'
                      rb'const seedTag = "([^"\n]+)";\nconst seed = "([A-Za-z0-9+/=]+)";\n', data)
    if not prefix:
        raise Refused('external')
    installation = prefix[1].decode('ascii')
    tag = prefix[2].decode('ascii')
    seed = base64.b64decode(prefix[3], validate=True)
    if not re.fullmatch(TAG, tag) or len(seed) > LIMIT or data != loader(tag, seed, installation):
        raise Refused('external')
    return tag, seed, installation


class Refused(Exception):
    pass


class Installed(NamedTuple):
    entry_revision: tuple
    version: tuple
    schemas: dict
    installation: Optional[str]
    slot_revision: Optional[tuple]


def release_version(tag):
    return tuple(map(int, re.fullmatch(TAG, tag).groups()))


def sha_ok(value):
    return isinstance(value, str) and re.fullmatch('[a-f0-9]{64}', value)


def directory(path):
    parts = path.split('/')
    if UID == 0 or len(path) > 1024 or parts[0] != '' or any(
        p in ('', '.', '..') or not p.isprintable() for p in parts[1:]
    ):
        raise Refused('unknown')
    fd = os.open('/', DIR_FLAGS)
    try:
        for part in parts[1:]:
            child = os.open(part, DIR_FLAGS, dir_fd=fd)
            os.close(fd)
            fd = child
            info = os.fstat(fd)
            if info.st_uid not in (0, UID) or info.st_mode & 0o022:
                raise Refused('unknown')
        if os.fstat(fd).st_uid != UID:
            raise Refused('unknown')
        return fd
    except BaseException:
        os.close(fd)
        raise


def capabilities(payload):
    declaration = re.search(rb'^const capabilities = (\{.*?^\});$', payload, re.M | re.S)
    try:
        value = json.loads(declaration[1]) if declaration else None
    except (ValueError, RecursionError):
        return None
    return value if isinstance(value, dict) and value and all(
        key and isinstance(schema, str) and schema for key, schema in value.items()
    ) else None


def installed(fd):
    try:
        listed = os.stat(BRIDGE, dir_fd=fd, follow_symlinks=False)
    except FileNotFoundError:
        return None
    if not slot_regular(listed, LOADER_LIMIT):
        raise Refused('external')
    with os.fdopen(os.open(BRIDGE, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW, dir_fd=fd), 'rb') as source:
        rev = slot_revision(listed)
        if slot_revision(os.fstat(source.fileno())) != rev:
            raise Refused('conflict')
        payload = source.read(LOADER_LIMIT + 1)
        if slot_revision(os.stat(BRIDGE, dir_fd=fd, follow_symlinks=False)) != rev:
            raise Refused('conflict')
        marked_loader = marker(source.fileno(), LOADER_MARKER)
        if marked_loader is None:
            marked_release = marker(source.fileno(), MARKER)
            if marked_release is None or len(payload) > LIMIT:
                raise Refused('external')
            tag, digest = marked_release
        else:
            tag, digest = marked_loader
        if hashlib.sha256(payload).hexdigest() != digest:
            raise Refused('external')
    installation = None
    if marked_loader:
        seed_tag, payload, installation = decode_loader(payload)
        if seed_tag != tag:
            raise Refused('external')
    current = release_version(tag)
    latest = None
    if installation is not None:
        try:
            for name in slot_candidates(fd):
                version, slot_rev, data = read_slot(fd, name, installation)
                if version > current:
                    latest, current, payload = slot_rev, version, data
        except (OSError, ValueError):
            raise Refused('conflict') from None
    schemas = capabilities(payload)
    if schemas is None:
        raise Refused('unknown')
    return Installed(rev, current, schemas, installation, latest)


def marker(fd, attr):
    try:
        tag, digest = os.getxattr(fd, attr).decode('ascii').split(':')
        if not re.fullmatch(TAG, tag) or not sha_ok(digest):
            raise ValueError()
        return tag, digest
    except OSError as exc:
        if exc.errno == errno.ENODATA:
            return None
        raise
    except ValueError:
        raise Refused('external') from None


def fixed_https_url(url):
    parts = urllib.parse.urlsplit(url)
    return parts.scheme == 'https' and parts.netloc in (
        'github.com', 'release-assets.githubusercontent.com', 'objects.githubusercontent.com',
    )


class ReleaseRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not fixed_https_url(newurl):
            raise Refused('failed')
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def download(url, target):
    # No environment proxy, netrc, cookies, or credentials. Only GitHub release redirects.
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), ReleaseRedirect())
    with opener.open(url, timeout=10) as response:
        total = 0
        while True:
            connected()
            chunk = response.read(65536)
            if not chunk:
                break
            total += len(chunk)
            if total > LIMIT:
                raise Refused('failed')
            target.write(chunk)


def connected():
    # Exactly one request: any further input or EOF means we must not commit.
    if select.select([sys.stdin.buffer], [], [], 0)[0]:
        raise Refused('failed')


def supports(schemas, required):
    return all(schemas.get(key) == value for key, value in required.items())


def publish(fd, staged_fd, destination):
    if destination == BRIDGE:
        require_empty(fd)
    elif has_manual_release(fd):
        raise Refused('conflict')
    connected()
    # The staged inode has no pathname to swap or clean up. linkat follows
    # our own procfs descriptor and publishes only if the destination is absent.
    try:
        os.link(f'/proc/self/fd/{staged_fd}', destination, dst_dir_fd=fd, follow_symlinks=True)
    except FileExistsError:
        raise Refused('conflict') from None
    except OSError:
        raise Refused('failed') from None


def require_empty(fd):
    try:
        os.stat(BRIDGE, dir_fd=fd, follow_symlinks=False)
    except FileNotFoundError:
        if not any(name.startswith(SLOT_PREFIX) or MANUAL_RELEASE_NAME.fullmatch(name)
                   for name in extension_names(fd)):
            return
    raise Refused('conflict')


def confirm_publication(path, fd, staged, tag, offered, installation, old):
    # The original descriptor protects the destination from clobber, not from
    # a directory move. Confirm the actual managed entry via the approved path.
    try:
        current = directory(path)
        try:
            if not os.path.samestat(os.fstat(fd), os.fstat(current)):
                return False
            active = installed(current)
            if (active is None or active.installation != installation
                    or active.version != release_version(tag) or active.schemas != offered):
                return False
            published = slot_revision(os.fstat(staged))
            if old is None:
                matches = active.entry_revision == published and active.slot_revision is None
            else:
                matches = active.entry_revision == old.entry_revision and active.slot_revision == published
            if not matches:
                return False
            # If the directory moved during inspection, avoid acknowledging an
            # observation from that detached descriptor as the approved path.
            observed = directory(path)
            try:
                if not os.path.samestat(os.fstat(current), os.fstat(observed)) or has_manual_release(observed):
                    return False
                if slot_revision(os.stat(BRIDGE, dir_fd=observed, follow_symlinks=False)) != active.entry_revision:
                    return False
                if old is not None:
                    slot = f'{SLOT_PREFIX}{tag}.slot'
                    return slot_revision(os.stat(slot, dir_fd=observed, follow_symlinks=False)) == published
                return True
            finally:
                os.close(observed)
        finally:
            os.close(current)
    except (OSError, Refused, ValueError):
        return False


def remove_managed(path, fd):
    if has_manual_release(fd):
        return 'external'
    entry = installed(fd)
    names = sorted(slot_candidates(fd))
    if entry is None:
        return 'external' if names else 'missing'
    if names and not entry.installation:
        return 'external'
    # Verify the entire set before touching it. Never scan outside this directory or
    # follow symlinks. Keep the loader until last so an interruption can be retried.
    try:
        targets = [(name, read_slot(fd, name, entry.installation)[1]) for name in reversed(names)]
        targets.append((BRIDGE, entry.entry_revision))
        if installed(fd) != entry or sorted(slot_candidates(fd)) != names or has_manual_release(fd):
            return 'conflict'
        for name, revision in targets:
            if slot_revision(os.stat(name, dir_fd=fd, follow_symlinks=False)) != revision:
                return 'conflict'
    except (OSError, ValueError):
        return 'conflict'
    removed = False
    try:
        for name, revision in targets:
            current = directory(path)
            try:
                connected()
                if (not os.path.samestat(os.fstat(fd), os.fstat(current))
                        or slot_revision(os.stat(BRIDGE, dir_fd=current, follow_symlinks=False)) != entry.entry_revision
                        or slot_revision(os.stat(name, dir_fd=current, follow_symlinks=False)) != revision):
                    raise Refused('conflict')
                os.unlink(name, dir_fd=current)
                removed = True
            finally:
                os.close(current)
        current = directory(path)
        try:
            if (not os.path.samestat(os.fstat(fd), os.fstat(current)) or installed(current) is not None
                    or any(slot_candidates(current)) or has_manual_release(current)):
                return 'unconfirmed'
            return 'removed'
        finally:
            os.close(current)
    except (OSError, Refused, ValueError):
        return 'unconfirmed' if removed else 'conflict'


def reconcile(request):
    path, action = request['directory'], request['action']
    if action not in ('inspect', 'first-install', 'update', 'remove'):
        raise Refused('unknown')
    if action != 'remove':
        operation, required = request['operation'], request['required']
        if (not isinstance(required, dict) or not BASELINE <= required.keys()
                or not isinstance(operation, str) or operation not in required):
            raise Refused('unknown')
    if action in ('first-install', 'update'):
        url, digest, offered = request['url'], request['sha256'], request['capabilities']
        release = re.fullmatch(RELEASE, url)
        if not release or not sha_ok(digest):
            raise Refused('unknown')
        tag = release[1]
    first_install = action == 'first-install'
    fd = directory(path)
    try:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Refused('conflict') from None
        if action == 'remove':
            return remove_managed(path, fd)
        if first_install:
            require_empty(fd)
            old = None
        else:
            if has_manual_release(fd):
                return 'external'
            old = installed(fd)
            if old is None:
                return 'missing'
            if supports(old.schemas, required):
                return 'compatible'
            if action == 'inspect':
                return 'insufficient'
        if not supports(offered, required):
            return 'insufficient'
        if old:
            # Only the freshly probed optional operation may change to its required
            # schema. Other operations, including the baseline wire contract, stay exact.
            preserved = {key: schema for key, schema in old.schemas.items()
                         if key != operation or key in BASELINE}
            if not supports(offered, preserved):
                return 'insufficient'
            if old.version >= release_version(tag):
                return 'conflict'
            if not old.installation:
                # A flat legacy file cannot be migrated without replacing it.
                return 'update-unavailable'
        installation = secrets.token_hex(16) if first_install else old.installation
        connected()
        try:
            staging = os.open('.', os.O_TMPFILE | os.O_RDWR, 0o600, dir_fd=fd)
        except OSError:
            raise Refused('failed') from None
        with os.fdopen(staging, 'w+b') as target:
            try:
                download(url, target)
                target.seek(0)
                payload = target.read(LIMIT + 1)
                if hashlib.sha256(payload).hexdigest() != digest or capabilities(payload) != offered:
                    raise Refused('failed')
                if old is None:
                    # The initial release is part of the single atomic publication.
                    # No live loader can see an incomplete seed or orphaned slot.
                    entry = loader(tag, payload, installation)
                    target.seek(0)
                    target.write(entry)
                    target.truncate()
                    target.flush()
                    loader_digest = hashlib.sha256(entry).hexdigest()
                    os.setxattr(staging, LOADER_MARKER, f'{tag}:{loader_digest}'.encode('ascii'), os.XATTR_CREATE)
                else:
                    stamp = f'{installation}:{tag}:{digest}'.encode('ascii')
                    os.setxattr(staging, 'user.kelpi.pi-slot-v1', stamp, os.XATTR_CREATE)
                os.fsync(staging)
            except OSError:
                raise Refused('failed') from None
            current = directory(path)
            try:
                if not os.path.samestat(os.fstat(fd), os.fstat(current)):
                    raise Refused('conflict')
                if first_install:
                    require_empty(current)
                elif installed(current) != old:
                    raise Refused('conflict')
            finally:
                os.close(current)
            if not slot_regular(os.fstat(staging), LOADER_LIMIT, links=0):
                raise Refused('conflict')
            # Publication is never a replacement. New Pi sessions choose the
            # highest verified version; the loader and earlier slots stay put.
            destination = BRIDGE if old is None else f'{SLOT_PREFIX}{tag}.slot'
            publish(fd, staging, destination)
            if not confirm_publication(path, fd, staging, tag, offered, installation, old):
                return 'unconfirmed'
            return 'installed'
    finally:
        os.close(fd)


def main():
    # Prevent a stalled download or a dead SSH peer from holding the lock indefinitely.
    import signal

    def deadline(*_):
        raise Refused('failed')

    signal.signal(signal.SIGALRM, deadline)
    signal.alarm(30)
    try:
        line = sys.stdin.buffer.readline(8193)
        if len(line) > 8192 or not line.endswith(b'\n'):
            raise Refused('unknown')
        result = reconcile(json.loads(line))
    except Refused as exc:
        result = str(exc)
    except (OSError, ValueError, TypeError, AttributeError, KeyError, RecursionError):
        result = 'unknown'
    print(result, flush=True)


if __name__ == '__main__':
    main()
