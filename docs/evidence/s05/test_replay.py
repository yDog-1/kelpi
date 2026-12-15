import subprocess
import sys
import tempfile
import unittest
from contextlib import nullcontext
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import replay


class FakeLease:
    package = "jp.ydog.kelpi.s05"
    endpoint = "tcp:23456"
    serial = "emulator-20670"
    port = 20668

    def __init__(self, fault=None, installed=False, rules=None):
        self.fault = fault
        self.base_installed = self.installed = installed
        self.rules = dict(rules or {})
        self.events = []
        self.pending_install = False
        self.running = True

    def text(self, *args):
        self.events.append(args)
        if args == ("shell", "getprop", "ro.kernel.qemu"):
            return "1\n"
        if args[:3] == ("shell", "pm", "list"):
            return f"package:{self.package}\n" if self.installed else ""
        raise AssertionError(args)

    def adb(self, *args):
        self.events.append(args)
        if args[0] == "install":
            assert not self.installed
            if self.fault == "install-late":
                self.pending_install = True
                raise subprocess.TimeoutExpired(args, 1)
            self.installed = True
            if self.fault == "install-applied":
                raise subprocess.TimeoutExpired(args, 1)
        elif args[0] == "uninstall":
            assert self.installed and not self.base_installed
            self.installed = False
        elif args[:2] == ("reverse", "--no-rebind"):
            if self.fault == "reverse-race":
                self.rules[args[2]] = args[3]
                self.events.append(("foreign-bind", args[2]))
            if args[2] in self.rules:
                raise subprocess.CalledProcessError(1, args)
            self.rules[args[2]] = args[3]
            if self.fault == "reverse-applied":
                raise subprocess.TimeoutExpired(args, 1)
        elif args[:2] == ("reverse", "--remove"):
            del self.rules[args[2]]
        elif args[:2] != ("shell", "rm"):
            raise AssertionError(args)

    def poll(self):
        return None if self.running else 0

    def terminate(self):
        try:
            with replay.invocation_lock(self.port, self.serial):
                raise AssertionError("The device lock was released before teardown")
        except SystemExit:
            pass
        if self.pending_install:
            self.installed = True
            self.events.append(("late-install-commits",))
        self.events.append(("discard", self.installed, dict(self.rules)))
        self.installed = self.base_installed
        self.rules.clear()
        self.pending_install = self.running = False

    def wait(self, *, timeout):
        assert not self.running
        return 0


class ReplayOwnershipTest(unittest.TestCase):
    def run_replay(self, lease):
        def preflight(*args, **kwargs):
            with self.assertRaisesRegex(SystemExit, "already owns"):
                with replay.invocation_lock(lease.port, lease.serial):
                    self.fail("The device lock was not held before ADB preflight")
            return "List of devices attached\n\n"

        def start_emulator(command, **kwargs):
            self.assertIn("-read-only", command)
            self.assertIn("-no-snapshot", command)
            self.assertEqual(f"tcp:127.0.0.1:{lease.port}", kwargs["env"]["ADB_SERVER_SOCKET"])
            return lease

        with tempfile.TemporaryDirectory() as temp:
            args = ["replay.py", "--adb", "fake-adb", "--emulator", "fake-emulator", "--port", str(lease.port),
                    "--serial", lease.serial, "--avd", "s05test", "--apk", "test.apk", "--output", str(Path(temp) / "out"),
                    "--mode", "complete"]
            with (
                patch.object(sys, "argv", args),
                patch.object(replay, "LOCK_ROOT", Path(temp) / "locks"),
                patch.object(replay, "verify_artifact"),
                patch.object(replay.subprocess, "check_output", side_effect=preflight),
                patch.object(replay.subprocess, "Popen", side_effect=start_emulator),
                patch.object(replay.subprocess, "run", return_value=SimpleNamespace(returncode=0, stdout="1\n")),
                patch.object(replay, "Emulator", return_value=lease),
                patch.object(replay, "LiveFixture") as fixture,
                patch.object(replay, "replay_case"),
            ):
                fixture.return_value.start.return_value = nullcontext(SimpleNamespace(port=23456))
                replay.main()

    def test_ambiguous_install_discards_lease_even_if_commit_is_late(self):
        for fault in ("install-late", "install-applied"):
            with self.subTest(fault=fault):
                lease = FakeLease(fault)
                with self.assertRaises(subprocess.TimeoutExpired):
                    self.run_replay(lease)
                self.assertEqual(("discard", True, {}), lease.events[-1])
                self.assertEqual(1, sum(args[:3] == ("shell", "pm", "list") for args in lease.events))
                self.assertEqual(fault == "install-late", ("late-install-commits",) in lease.events)
                self.assertNotIn(("uninstall", lease.package), lease.events)
                self.assertFalse(lease.installed or lease.running)

    def test_definite_success_removes_only_the_owned_fixture(self):
        lease = FakeLease(rules={"tcp:11111": "tcp:22222"})
        self.run_replay(lease)
        self.assertIn(("reverse", "--remove", lease.endpoint), lease.events)
        self.assertIn(("uninstall", lease.package), lease.events)
        self.assertEqual(("discard", False, {"tcp:11111": "tcp:22222"}), lease.events[-1])

    def test_no_rebind_refusal_does_not_remove_identical_foreign_rule(self):
        for fault, rules in (("reverse-race", {}), (None, {FakeLease.endpoint: FakeLease.endpoint})):
            with self.subTest(fault=fault):
                lease = FakeLease(fault, rules=rules)
                with self.assertRaises(subprocess.CalledProcessError):
                    self.run_replay(lease)
                self.assertNotIn(("reverse", "--remove", lease.endpoint), lease.events)
                self.assertEqual(("discard", False, {lease.endpoint: lease.endpoint}), lease.events[-1])

    def test_ambiguous_reverse_discards_lease_without_removing_by_guess(self):
        lease = FakeLease("reverse-applied")
        with self.assertRaises(subprocess.TimeoutExpired):
            self.run_replay(lease)
        self.assertNotIn(("reverse", "--remove", lease.endpoint), lease.events)
        self.assertEqual(("discard", False, {lease.endpoint: lease.endpoint}), lease.events[-1])
        self.assertFalse(lease.running or lease.rules)

    def test_existing_package_is_neither_replaced_nor_uninstalled(self):
        lease = FakeLease(installed=True)
        with self.assertRaisesRegex(SystemExit, "already has"):
            self.run_replay(lease)
        self.assertTrue(lease.installed)
        self.assertFalse(any(args[0] in ("install", "uninstall") for args in lease.events))

    def test_same_device_replay_is_refused_before_preflight(self):
        lease = FakeLease()
        with tempfile.TemporaryDirectory() as temp, patch.object(replay, "LOCK_ROOT", Path(temp) / "locks"):
            with replay.invocation_lock(lease.port, lease.serial):
                with self.assertRaisesRegex(SystemExit, "already owns"):
                    with replay.invocation_lock(lease.port, lease.serial):
                        self.fail("Another replay acquired the occupied device lock")
                with replay.invocation_lock(lease.port, "emulator-20672"):
                    pass
            with replay.invocation_lock(lease.port, lease.serial):
                pass


if __name__ == "__main__":
    unittest.main()
