#!/usr/bin/env python3
"""Check replay startup without an emulator."""
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPLAY = Path(__file__).with_name("inbox-smoke.py")


class ReplayStartupTest(unittest.TestCase):
    def test_optimized_python_never_calls_adb(self):
        for flags, optimize in [(["-O"], None), ([], "1")]:
            with self.subTest(flags=flags, optimize=optimize), tempfile.TemporaryDirectory() as directory:
                adb = Path(directory) / "adb"
                marker = Path(directory) / "adb-called"
                adb.write_text('#!/bin/sh\nprintf "called\\n" > "$ADB_MARKER"\n', encoding="utf-8")
                adb.chmod(0o700)
                env = dict(os.environ, ADB_MARKER=str(marker))
                env.pop("PYTHONOPTIMIZE", None)
                if optimize is not None:
                    env["PYTHONOPTIMIZE"] = optimize
                result = subprocess.run(
                    [sys.executable, *flags, str(REPLAY), str(adb), "36570", "emulator-16642", "test-avd"],
                    capture_output=True, text=True, env=env, timeout=10,
                )
                self.assertFalse(marker.exists(), "Optimized replay invoked ADB")
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("Inbox replay requires assertions.", result.stderr)


if __name__ == "__main__":
    unittest.main()
