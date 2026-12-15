#!/usr/bin/env python3
"""Hermetic safety tests: python3 -m unittest discover -s docs/evidence/k02/backup -p 'test_*.py'."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

GUARD = Path(__file__).resolve().with_name("guard.sh")


class GuardTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.log = self.root / "adb.log"
        self.guard = self.root / "guard.sh"
        self.guard.write_text(GUARD.read_text())
        (self.root / "check-server.py").write_text("import sys; sys.exit(0)\n")
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.stub("readlink", '''
import os, sys
mode = os.environ.get("READLINK_MODE", "ok")
if mode == "fail": sys.exit(1)
if mode == "empty": sys.exit(0)
if "/1/" in sys.argv[1]: print("net:[3]")
elif mode == "mismatch" and "/self/" not in sys.argv[1]: print("net:[2]")
else: print("net:[1]")
''')
        self.stub("ip", '''
import os, sys
mode = os.environ.get("IP_MODE", "ok")
if mode == "fail": sys.exit(1)
if mode == "empty": sys.exit(0)
if mode == "malformed": print("{")
elif mode == "extra": print('[{"ifname":"lo"},{"ifname":"eth0"}]')
else: print('[{"ifname":"lo"}]')
''')
        self.stub("adb", '''
import json, os, sys
with open(os.environ["LOG"], "a") as f: f.write(json.dumps(sys.argv[1:]) + "\\n")
a = sys.argv[1:]
if a[-1:] == ["devices"]:
    print(os.environ.get("DEVICES", "List of devices attached\\nemulator-15574\\tdevice"))
    sys.exit(int(os.environ.get("DEVICES_STATUS", "0")))
if a[-3:] == ["shell", "getprop", "ro.kernel.qemu"]:
    print(os.environ.get("QEMU", "1"))
    sys.exit(int(os.environ.get("QEMU_STATUS", "0")))
if a[-4:] == ["shell", "bmgr", "list", "transports"]:
    print(os.environ.get("TRANSPORTS", "  * com.android.localtransport/.LocalTransport"))
    sys.exit(int(os.environ.get("TRANSPORT_STATUS", "0")))
sys.exit(99)
''')
        self.env = {"PATH": str(self.bin) + os.pathsep + os.environ.get("PATH", os.defpath),
                    "K02_ADB_SERVER_PORT": "15571", "ANDROID_SERIAL": "emulator-15574",
                    "K02_EMULATOR_PID": str(os.getpid()), "K02_ADB_SERVER_PID": str(os.getpid()), "LOG": str(self.log)}

    def stub(self, name, body):
        path = self.bin / name
        path.write_text("#!" + sys.executable + "\n" + body)
        path.chmod(0o755)

    def run_guard(self, **env):
        return subprocess.run(["bash", str(self.guard)], env={**self.env, **env},
                              text=True, capture_output=True, timeout=10)

    def calls(self):
        return [json.loads(line) for line in self.log.read_text().splitlines()] if self.log.exists() else []

    def test_success_uses_only_private_explicit_adb(self):
        result = self.run_guard()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("GUARD_PASS", result.stdout)
        calls = self.calls()
        self.assertEqual(len(calls), 3)
        for call in calls:
            self.assertEqual(call[:6], ["-H", "127.0.0.1", "-P", "15571", "-s", "emulator-15574"])

    def test_invalid_private_target_rejected_before_adb(self):
        for env in ({"K02_ADB_SERVER_PORT": "5037"}, {"K02_ADB_SERVER_PORT": "0"},
                    {"ANDROID_SERIAL": "device"}, {"K02_EMULATOR_PID": "0"}):
            with self.subTest(env=env):
                self.assertNotEqual(self.run_guard(**env).returncode, 0)
                self.assertEqual(self.calls(), [])

    def test_namespace_queries_fail_closed_before_adb(self):
        for env in ({"READLINK_MODE": "fail"}, {"READLINK_MODE": "empty"},
                    {"READLINK_MODE": "mismatch"}, {"IP_MODE": "fail"}, {"IP_MODE": "empty"},
                    {"IP_MODE": "malformed"}, {"IP_MODE": "extra"}):
            with self.subTest(env=env):
                result = self.run_guard(**env)
                self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertNotIn("GUARD_PASS", result.stdout)
                self.assertEqual(self.calls(), [])

    def test_getprop_failure_or_non_emulator_rejected(self):
        for env in ({"QEMU_STATUS": "1"}, {"QEMU": ""}, {"QEMU": "0"}):
            with self.subTest(env=env):
                self.log.unlink(missing_ok=True)
                result = self.run_guard(**env)
                self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertNotIn("GUARD_PASS", result.stdout)
                self.assertEqual(len(self.calls()), 2)

    def test_device_list_failure_or_extra_device_rejected(self):
        for env in ({"DEVICES_STATUS": "1"}, {"DEVICES": ""},
                    {"DEVICES": "List of devices attached\nemulator-15574\tdevice\nother\tdevice"}):
            with self.subTest(env=env):
                self.log.unlink(missing_ok=True)
                result = self.run_guard(**env)
                self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(len(self.calls()), 1)

    def test_transport_failure_and_ambiguity_rejected(self):
        for env in ({"TRANSPORT_STATUS": "1"}, {"TRANSPORTS": ""},
                    {"TRANSPORTS": "  * other/Transport"},
                    {"TRANSPORTS": "  * com.android.localtransport/.LocalTransport\n  * other/Transport"}):
            with self.subTest(env=env):
                self.log.unlink(missing_ok=True)
                result = self.run_guard(**env)
                self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertNotIn("GUARD_PASS", result.stdout)


class ServerCheckTests(unittest.TestCase):
    def test_non_adb_and_missing_pids_are_rejected(self):
        checker = GUARD.with_name("check-server.py")
        for pid in (os.getpid(), 2147483647):
            with self.subTest(pid=pid):
                result = subprocess.run([sys.executable, str(checker), str(pid), "15571"],
                                        capture_output=True, text=True, timeout=10)
                self.assertNotEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == "__main__":
    unittest.main()
