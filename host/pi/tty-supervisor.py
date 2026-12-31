#!/usr/bin/env python3
"""Fixture-only Linux PTY supervisor for the bridge tests."""
import ctypes
import fcntl
import os
import pty
import signal
import subprocess
import sys
import termios


def main():
    if len(sys.argv) < 3 or sys.argv[1] not in ("discard", "stderr"):
        raise SystemExit("usage: tty-supervisor.py {discard|stderr} PROGRAM [ARG ...]")
    output, *argv = sys.argv[1:]

    os.setsid()
    master, slave = pty.openpty()
    try:
        fcntl.ioctl(slave, termios.TIOCSCTTY, 0)
        signal.signal(signal.SIGTTOU, signal.SIG_IGN)
        parent = os.getpid()

        def setup_child():
            os.setpgrp()
            libc = ctypes.CDLL(None, use_errno=True)
            if libc.prctl(1, signal.SIGKILL, 0, 0, 0) != 0:  # PR_SET_PDEATHSIG
                error = ctypes.get_errno()
                raise OSError(error, os.strerror(error))
            if os.getppid() != parent:
                os._exit(127)

        with subprocess.Popen(argv, stdin=subprocess.PIPE,
                              stdout=sys.stderr if output == "stderr" else subprocess.DEVNULL,
                              preexec_fn=setup_child) as child:
            try:
                os.tcsetpgrp(slave, child.pid)
                print(child.pid, flush=True)
                for command in sys.stdin:
                    os.tcsetpgrp(slave, child.pid if command.strip() == "foreground" else os.getpgrp())
                    print(os.tcgetpgrp(slave), flush=True)
            finally:
                child.stdin.close()
                try:
                    child.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    child.kill()
                    child.wait()
        return child.returncode if output == "discard" else 0
    finally:
        signal.signal(signal.SIGHUP, signal.SIG_IGN)
        os.close(slave)
        os.close(master)


if __name__ == "__main__":
    sys.exit(main())
