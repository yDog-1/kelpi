package jp.ydog.kelpi.session

import jp.ydog.kelpi.history.HistoryReader

/** No source path, caller-selected destination, shell command, or session header reaches this program. */
internal val savedHistoryContinuationScript =
    """
    import contextlib, hashlib, os, pwd, re, resource, signal, stat, sys

    ROOT = '$CONTINUATION_SCRATCH'
    INPUT = 'input.jsonl'
    LIMIT = ${HistoryReader.MAX_FILE_BYTES}

    class Refused(Exception):
        pass

    def require(condition):
        if not condition:
            raise Refused()

    def key(info):
        return (info.st_dev, info.st_ino)

    def stamp(info):
        return key(info) + (info.st_ctime_ns,)

    def at(parent, name):
        return os.stat(name, dir_fd=parent, follow_symlinks=False)

    def private(info, mode, kind):
        return kind(info.st_mode) and info.st_uid == os.geteuid() and stat.S_IMODE(info.st_mode) == mode

    def regular(info):
        return private(info, 0o600, stat.S_ISREG) and info.st_nlink == 1 and 0 <= info.st_size <= LIMIT

    def directory(stack, name, parent=None):
        fd = os.open(name, os.O_DIRECTORY | os.O_NOFOLLOW | os.O_RDONLY, dir_fd=parent)
        stack.callback(os.close, fd)
        return fd

    def scratch_directory(stack, create):
        home = pwd.getpwuid(os.geteuid()).pw_dir
        require(home.startswith('/'))
        parent = directory(stack, '/')
        root = os.fstat(parent)
        require(root.st_uid == 0 and root.st_mode & 0o022 == 0)
        for part in home[1:].split('/'):
            require(part not in ('', '.', '..'))
            parent = directory(stack, part, parent)
            info = os.fstat(parent)
            require(info.st_uid in (0, os.geteuid()) and info.st_mode & 0o022 == 0)
        require(os.fstat(parent).st_uid == os.geteuid())
        if create:
            try:
                os.mkdir(ROOT, 0o700, dir_fd=parent)
            except FileExistsError:
                pass
        scratch = directory(stack, ROOT, parent)
        require(private(os.fstat(scratch), 0o700, stat.S_ISDIR))
        return scratch

    def same_attempt(scratch, token, attempt):
        info = at(scratch, token)
        require(private(info, 0o700, stat.S_ISDIR) and key(info) == key(os.fstat(attempt)))
        return info

    def artifact(scratch, token, attempt):
        info = same_attempt(scratch, token, attempt)
        file = at(attempt, INPUT)
        require(regular(file))
        identity = key(os.fstat(scratch)) + stamp(info) + stamp(file) + (file.st_size,)
        return file, ':'.join(map(str, identity))

    def remove_empty(scratch, token, attempt):
        same_attempt(scratch, token, attempt)
        os.rmdir(token, dir_fd=scratch)

    def stage(stack, token, arg):
        require(re.fullmatch('[0-9]{1,7}', arg))
        size = int(arg)
        require(0 < size <= LIMIT)
        # Exec has no write half-close. Read one fixed-length frame, before touching storage.
        expected = sys.stdin.buffer.read(32)
        data = sys.stdin.buffer.read(size)
        require(len(data) == size and hashlib.sha256(data).digest() == expected)
        try:
            scratch = scratch_directory(stack, True)
        except OSError:
            raise Refused()
        try:
            os.mkdir(token, 0o700, dir_fd=scratch)
        except FileExistsError:
            raise Refused()
        attempt = None
        fd = None
        try:
            attempt = directory(stack, token, scratch)
            same_attempt(scratch, token, attempt)
            fd = os.open(INPUT, os.O_RDWR | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=attempt)
            stack.callback(os.close, fd)
            require(regular(os.fstat(fd)))
            with os.fdopen(fd, 'r+b', closefd=False) as file:
                require(file.write(data) == size)
                file.flush()
                written = stamp(os.fstat(fd))
                file.seek(0)
                actual = file.read(size + 1)
                require(len(actual) == size and hashlib.sha256(actual).digest() == expected)
            info, identity = artifact(scratch, token, attempt)
            require(info.st_size == size and stamp(info) == stamp(os.fstat(fd)) == written)
            return 'STAGED ' + expected.hex() + ' ' + identity
        except Exception:
            # Only roll back entries actually reserved by this process, using its held descriptors.
            if attempt is None:
                raise RuntimeError()
            try:
                same_attempt(scratch, token, attempt)
                if fd is not None:
                    entry = at(attempt, INPUT)
                    require(regular(entry) and stamp(entry) == stamp(os.fstat(fd)))
                    os.unlink(INPUT, dir_fd=attempt)
                remove_empty(scratch, token, attempt)
            except Exception:
                raise RuntimeError()
            raise Refused()

    def cleanup(stack, token, identity):
        require(re.fullmatch('[0-9]{1,20}(:[0-9]{1,20}){8}', identity))
        require(sys.stdin.buffer.read(1) == bytes([1]))
        try:
            scratch = scratch_directory(stack, False)
            attempt = directory(stack, token, scratch)
            with os.scandir(attempt) as entries:
                require(next(entries, None) is not None and next(entries, None) is None)
            require(artifact(scratch, token, attempt)[1] == identity)
        except OSError:
            raise Refused()
        # From this point on an exception means the removal may be partial.
        try:
            os.unlink(INPUT, dir_fd=attempt)
            remove_empty(scratch, token, attempt)
        except Exception:
            raise RuntimeError()
        return 'REMOVED'

    def run():
        token, action, arg = sys.argv[1:]
        if not re.fullmatch('[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}', token):
            raise ValueError()
        try:
            require(sys.platform == 'linux' and os.O_NOFOLLOW != 0)
            os.umask(0o077)
            resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
            signal.alarm(12)
            with contextlib.ExitStack() as stack:
                if action == 'stage':
                    result = stage(stack, token, arg)
                elif action == 'cleanup':
                    result = cleanup(stack, token, arg)
                else:
                    raise Refused()
        except Refused:
            result = 'REFUSED'
        print(token + ' ' + result, flush=True)

    try:
        run()
    except Exception:
        sys.exit(1)
    """.trimIndent()
