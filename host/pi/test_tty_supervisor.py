import ctypes
import os
from pathlib import Path
import select
import signal
import subprocess
import sys
import time
import unittest

SUPERVISOR = Path(__file__).with_name("tty-supervisor.py")
STUB = """
import signal
import sys
signal.signal(signal.SIGTERM, signal.SIG_IGN)
signal.signal(signal.SIGHUP, signal.SIG_IGN)
print("ready", file=sys.stderr, flush=True)
signal.pause()
"""


class SupervisorTest(unittest.TestCase):
    def test_forced_supervisor_exit_kills_its_fixture(self):
        libc = ctypes.CDLL(None, use_errno=True)
        # Adopt the child after its supervisor dies so this test can reap it and verify its exit status.
        if libc.prctl(36, 1, 0, 0, 0) != 0:  # PR_SET_CHILD_SUBREAPER
            raise OSError(ctypes.get_errno(), "could not become a subreaper")
        self.addCleanup(libc.prctl, 36, 0, 0, 0, 0)
        with subprocess.Popen(
            [sys.executable, str(SUPERVISOR), "stderr", sys.executable, "-c", STUB],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        ) as supervisor:
            pid = None
            try:
                self.assertTrue(select.select([supervisor.stdout], [], [], 5)[0], "missing fixture PID")
                pid = int(supervisor.stdout.readline())
                self.assertTrue(select.select([supervisor.stderr], [], [], 5)[0], "fixture did not start")
                self.assertEqual(supervisor.stderr.readline(), b"ready\n")
                supervisor.kill()
                self.assertEqual(supervisor.wait(timeout=2), -signal.SIGKILL)
                deadline = time.monotonic() + 2
                while time.monotonic() < deadline:
                    exited, status = os.waitpid(pid, os.WNOHANG)
                    if exited:
                        pid = None
                        self.assertTrue(os.WIFSIGNALED(status))
                        self.assertEqual(os.WTERMSIG(status), signal.SIGKILL)
                        return
                    time.sleep(0.02)
                self.fail("fixture survived the supervisor kill")
            finally:
                if supervisor.poll() is None:
                    supervisor.kill()
                    supervisor.wait(timeout=2)
                if pid is not None:
                    try:
                        os.kill(pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                    os.waitpid(pid, 0)


if __name__ == "__main__":
    unittest.main()
