#!/usr/bin/env python3
"""Check that cleanup reports ADB failures and still stops every fixture."""
import subprocess
import unittest
from unittest.mock import Mock, patch

from run import cleanup


class CleanupTest(unittest.TestCase):
    @patch("run.subprocess.run")
    def test_uninstall_timeout_does_not_skip_fixtures(self, adb_run):
        adb_run.side_effect = [
            subprocess.CompletedProcess([], 0, "", ""),
            subprocess.TimeoutExpired("adb uninstall", 10),
        ]
        fixtures = [Mock(), Mock()]
        errors = cleanup(["adb", "-s", "emulator-1"], fixtures, None, None)
        self.assertEqual(len(errors), 1)
        self.assertIn("uninstall probe", errors[0])
        self.assertEqual(adb_run.call_args.kwargs["timeout"], 10)
        for fixture in fixtures:
            fixture.terminate.assert_called_once()
            fixture.wait.assert_called_once_with(timeout=25)

    @patch("run.subprocess.run")
    def test_uninstall_failure_is_reported(self, adb_run):
        adb_run.side_effect = [
            subprocess.CompletedProcess([], 0, "", ""),
            subprocess.CompletedProcess([], 0, "Failure [DELETE_FAILED_INTERNAL_ERROR]", ""),
        ]
        fixture = Mock()
        errors = cleanup(["adb"], [fixture], None, None)
        self.assertIn("DELETE_FAILED_INTERNAL_ERROR", errors[0])
        fixture.terminate.assert_called_once()

    @patch("run.subprocess.run")
    def test_fixture_failure_does_not_skip_next_fixture(self, adb_run):
        adb_run.side_effect = [
            subprocess.CompletedProcess([], 0, "", ""),
            subprocess.CompletedProcess([], 0, "Success\n", ""),
        ]
        first, second = Mock(), Mock()
        first.terminate.side_effect = OSError("failed")
        errors = cleanup(["adb"], [first, second], None, None)
        self.assertIn("fixture 1", errors[0])
        second.terminate.assert_called_once()


if __name__ == "__main__":
    unittest.main()
