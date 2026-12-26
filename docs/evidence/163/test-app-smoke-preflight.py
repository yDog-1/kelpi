#!/usr/bin/env python3
"""Test the smoke runner's argument checks without starting Gradle or Core."""

import os
from pathlib import Path
import subprocess
import unittest


RUNNER = Path(__file__).with_name("run-app-core-smoke.sh")


class SmokePreflightTest(unittest.TestCase):
    def run_runner(self, *args, extra_env=None):
        env = os.environ.copy()
        env.pop("JAVA_HOME", None)
        env.pop("ORG_GRADLE_PROJECT_kelpiWatchSdkRepo", None)
        if extra_env:
            env.update(extra_env)
        return subprocess.run(
            ["bash", str(RUNNER), "unused-archive", *args],
            env=env,
            capture_output=True,
            text=True,
            check=False,
        )

    def test_rejects_local_sdk_property(self):
        for args in (
            ("-PkelpiWatchSdkRepo",),
            ("-PkelpiWatchSdkRepo=/tmp/sdk",),
            ("-P", "kelpiWatchSdkRepo=/tmp/sdk"),
            ("--project-prop", "kelpiWatchSdkRepo"),
            ("--project-prop=kelpiWatchSdkRepo=/tmp/sdk",),
        ):
            with self.subTest(args=args):
                result = self.run_runner(*args)
                self.assertEqual(2, result.returncode, result.stderr)
                self.assertIn("kelpiWatchSdkRepo is incompatible", result.stderr)

    def test_rejects_environment_property_even_when_empty(self):
        result = self.run_runner(extra_env={"ORG_GRADLE_PROJECT_kelpiWatchSdkRepo": ""})
        self.assertEqual(2, result.returncode, result.stderr)
        self.assertIn("ORG_GRADLE_PROJECT_kelpiWatchSdkRepo is incompatible", result.stderr)

    def test_unrelated_properties_pass_property_check(self):
        result = self.run_runner("-PkelpiWatchSdkRepoExtra=/tmp/sdk")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("set JDK 17 JAVA_HOME", result.stderr)
        self.assertNotIn("incompatible", result.stderr)


if __name__ == "__main__":
    unittest.main()
