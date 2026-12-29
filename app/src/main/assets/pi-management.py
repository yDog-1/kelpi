"""One-shot Linux helper. The fixed SSH command receives one JSON line on stdin."""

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
import urllib.parse
import urllib.request

BRIDGE = 'kelpi-bridge.ts'
MARKER = 'user.kelpi.pi-release'
LIMIT = 1024 * 1024
UID = os.geteuid()
DIR_FLAGS = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
TAG = r'v(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})'
RELEASE = rf'https://github\.com/yDog-1/kelpi/releases/download/({TAG})/kelpi-bridge-\1\.ts'


class Refused(Exception):
    pass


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


def revision(info):
    return (info.st_dev, info.st_ino, info.st_size, info.st_ctime_ns, info.st_mtime_ns)


def regular(info):
    return (stat.S_ISREG(info.st_mode) and info.st_uid == UID and info.st_nlink == 1
            and stat.S_IMODE(info.st_mode) == 0o600 and 0 < info.st_size <= LIMIT)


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
    if not regular(listed):
        raise Refused('external')
    with os.fdopen(os.open(BRIDGE, os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW, dir_fd=fd), 'rb') as source:
        if revision(os.fstat(source.fileno())) != revision(listed):
            raise Refused('conflict')
        try:
            tag, digest = os.getxattr(source.fileno(), MARKER).decode('ascii').split(':')
            if not re.fullmatch(TAG, tag) or not sha_ok(digest):
                raise ValueError()
        except OSError as exc:
            if exc.errno == errno.ENODATA:
                raise Refused('external') from None
            raise
        except ValueError:
            raise Refused('external') from None
        payload = source.read(LIMIT + 1)
        if revision(os.stat(BRIDGE, dir_fd=fd, follow_symlinks=False)) != revision(listed):
            raise Refused('conflict')
        if hashlib.sha256(payload).hexdigest() != digest:
            raise Refused('external')
    schemas = capabilities(payload)
    if schemas is None:
        raise Refused('unknown')
    return (revision(listed), release_version(tag), schemas)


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


def reconcile(request):
    path, url, digest, offered, required, write = (request[k] for k in (
        'directory', 'url', 'sha256', 'capabilities', 'required', 'write',
    ))
    release = re.fullmatch(RELEASE, url)
    if not release or not sha_ok(digest) or not required or type(write) is not bool:
        raise Refused('unknown')
    tag = release[1]
    fd = directory(path)
    try:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Refused('conflict') from None
        old = installed(fd)
        if old and supports(old[2], required):
            return 'compatible'
        if not write:
            return 'insufficient' if old else 'missing'
        # Keep every existing operation and schema, not just the triggering operation.
        if not supports(offered, required) or (old and not supports(offered, old[2])):
            return 'insufficient'
        if old:
            if old[1] >= release_version(tag):
                return 'conflict'
            # flock only excludes other Kelpi attempts. Linux rename cannot compare
            # the destination inode/revision at commit; a manual writer need not lock.
            # Do not even fetch where safe replacement cannot be guaranteed.
            return 'update-unavailable'
        connected()
        temp = '.kelpi-bridge-' + secrets.token_hex(16) + '.tmp'
        with os.fdopen(os.open(temp, os.O_RDWR | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=fd), 'w+b') as target:
            try:
                try:
                    download(url, target)
                    target.seek(0)
                    payload = target.read(LIMIT + 1)
                    if hashlib.sha256(payload).hexdigest() != digest or capabilities(payload) != offered:
                        raise Refused('failed')
                    os.setxattr(target.fileno(), MARKER, f'{tag}:{digest}'.encode('ascii'), os.XATTR_CREATE)
                    os.fsync(target.fileno())
                except OSError:
                    raise Refused('failed') from None
                staged = os.fstat(target.fileno())
                current = directory(path)
                try:
                    if not os.path.samestat(os.fstat(fd), os.fstat(current)) or installed(fd) != old:
                        raise Refused('conflict')
                finally:
                    os.close(current)
                if not regular(staged) or revision(os.stat(temp, dir_fd=fd, follow_symlinks=False)) != revision(staged):
                    raise Refused('conflict')
                connected()
                # Atomic no-clobber publish. Even an installer that does not use
                # our lock and creates the file on this exact boundary wins.
                try:
                    os.link(temp, BRIDGE, src_dir_fd=fd, dst_dir_fd=fd, follow_symlinks=False)
                except FileExistsError:
                    raise Refused('conflict') from None
                return 'installed'
            finally:
                os.unlink(temp, dir_fd=fd)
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
