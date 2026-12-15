#!/usr/bin/env python3
"""Exercise the backup runner against simulated guard and ADB commands only."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

RUNNER = Path(__file__).resolve().with_name("run.sh")
PACKAGE = "jp.ydog.kelpi.k02backup"


class RunnerTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.runner = self.root / "run.sh"
        self.runner.write_text(RUNNER.read_text())
        guard = self.root / "guard.sh"
        guard.write_text('#!/bin/sh\necho guard >> "$EVENTS"\ncount=$(grep -c "^guard$" "$EVENTS")\n[ "$count" != "${GUARD_FAIL_AT:-never}" ] || exit 1\nexit "${GUARD_STATUS:-0}"\n')
        guard.chmod(0o755)
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.sdk = self.root / "sdk"
        aapt = self.sdk / "build-tools/36.0.0/aapt"
        aapt.parent.mkdir(parents=True)
        aapt.write_text('#!' + sys.executable + '\nimport os,sys\nprint(os.environ.get("APK_INFO", "package: name=\'jp.ydog.kelpi.k02backup\' versionCode=\'\'"))\nsys.exit(int(os.environ.get("AAPT_STATUS", "0")))\n')
        aapt.chmod(0o755)
        adb = self.bin / "adb"
        adb.write_text("#!" + sys.executable + '''
import json, os, sys
args = sys.argv[1:]
with open(os.environ["EVENTS"], "a") as f: f.write(json.dumps(args) + "\\n")
if args[:6] != ["-H", "127.0.0.1", "-P", "15571", "-s", "emulator-15574"]: sys.exit(99)
a = args[6:]
if a[:4] == ["shell", "pm", "list", "packages"]:
    print(os.environ.get("PM_OUTPUT", ""), end="")
    print(os.environ.get("PM_ERROR", ""), end="", file=sys.stderr)
elif a[:1] == ["install"]:
    print(os.environ.get("INSTALL_OUTPUT", "Performing Streamed Install\\nSuccess"))
elif a[:3] == ["shell", "am", "instrument"]:
    phase = a[a.index("phase") + 1]
    print(os.environ.get("PHASE_" + phase.upper(), {"seed":"SEED_PASS", "fresh":"FRESH_PASS", "verify":"RESTORE_PASS"}[phase] + "\\nINSTRUMENTATION_CODE: -1"))
    if phase == "seed": sys.exit(int(os.environ.get("SEED_STATUS", "0")))
elif a == ["shell", "bmgr", "enable", "true"]:
    print("Backup Manager now enabled")
elif a == ["shell", "bmgr", "autorestore", "false"]:
    print("Auto restore is now disabled for user 0")
elif a[:1] == ["uninstall"]:
    print("Success")
    sys.exit(int(os.environ.get("UNINSTALL_STATUS", "0")))
elif a[:3] == ["shell", "bmgr", "backupnow"]:
    print(os.environ.get("BACKUP", "Package jp.ydog.kelpi.k02backup with result: Success\\nBackup finished with result: Success"))
elif a == ["shell", "bmgr", "list", "sets"]:
    print(os.environ.get("SETS", "  1234abcd : Local disk image"))
elif a[:3] == ["shell", "bmgr", "restore"]:
    print(os.environ.get("RESTORE", "restoreFinished: 0"))
sys.exit(int(os.environ.get("ADB_STATUS", "0")))
''')
        adb.chmod(0o755)
        self.events = self.root / "events"
        self.apk = self.root / "fixture.apk"
        self.apk.touch()
        self.env = {"PATH": str(self.bin) + os.pathsep + os.environ.get("PATH", os.defpath),
                    "EVENTS": str(self.events), "ANDROID_HOME": str(self.sdk), "K02_ADB_SERVER_PORT": "15571",
                    "ANDROID_SERIAL": "emulator-15574", "K02_EMULATOR_PID": str(os.getpid()),
                    "K02_ADB_SERVER_PID": str(os.getpid())}

    def run_runner(self, **env):
        self.events.unlink(missing_ok=True)
        result = subprocess.run(["bash", str(self.runner), str(self.apk)],
                                env={**self.env, **env}, capture_output=True, text=True, timeout=10)
        events = self.events.read_text().splitlines() if self.events.exists() else []
        return result, [json.loads(e) if e.startswith("[") else e for e in events]

    def test_success_restores_selected_token_with_private_adb(self):
        result, events = self.run_runner()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("PROOF_PASS", result.stdout)
        calls = [e for e in events if isinstance(e, list)]
        self.assertTrue(all(e[:6] == ["-H", "127.0.0.1", "-P", "15571", "-s", "emulator-15574"] for e in calls))
        self.assertIn(["shell", "bmgr", "restore", "1234abcd", PACKAGE], [e[6:] for e in calls])
        self.assertEqual([e[6:] for e in calls].count(["uninstall", PACKAGE]), 2)
        phases = [e for e in calls if e[6:9] == ["shell", "am", "instrument"]]
        self.assertEqual(len(phases), 3)
        nonces = [e[e.index("nonce") + 1] for e in phases]
        self.assertEqual(len(set(nonces)), 1)
        self.assertRegex(nonces[0], r"^[0-9a-f]{32}$")
        _, next_events = self.run_runner()
        next_phases = [e for e in next_events if isinstance(e, list) and e[6:9] == ["shell", "am", "instrument"]]
        self.assertNotEqual(nonces[0], next_phases[0][next_phases[0].index("nonce") + 1])
        for index, e in enumerate(events):
            if isinstance(e, list) and e[6:9] in (["shell", "bmgr", "backupnow"], ["shell", "bmgr", "restore"],
                                                   ["shell", "bmgr", "enable"], ["shell", "bmgr", "autorestore"],
                                                   ["shell", "bmgr", "list"]):
                self.assertEqual(events[index - 1], "guard")

    def test_wrong_or_unreadable_apk_never_contacts_device(self):
        for env in ({"APK_INFO": "package: name='other.package'"}, {"APK_INFO": ""}, {"AAPT_STATUS": "1"}):
            with self.subTest(env=env):
                result, events = self.run_runner(**env)
                self.assertNotEqual(result.returncode, 0, result.stdout)
                self.assertEqual(events, [])

    def test_package_manager_error_never_installs(self):
        for output in ("Error: package manager unavailable\n", "package:jp.ydog.kelpi.k02backup\n", "unexpected\n"):
            with self.subTest(output=output):
                result, events = self.run_runner(PM_OUTPUT=output)
                self.assertNotEqual(result.returncode, 0, result.stdout)
                self.assertFalse(any(isinstance(e, list) and e[6:7] == ["install"] for e in events))
        result, events = self.run_runner(PM_ERROR="Error: package manager unavailable\n")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(any(isinstance(e, list) and e[6:7] == ["install"] for e in events))

    def test_unconfirmed_install_never_takes_cleanup_ownership(self):
        for output in ("Failure [error]", "", "Success\nFailure [error]"):
            with self.subTest(output=output):
                result, events = self.run_runner(INSTALL_OUTPUT=output)
                self.assertNotEqual(result.returncode, 0, result.stdout)
                self.assertFalse(any(isinstance(e, list) and e[6:7] == ["uninstall"] for e in events))
                self.assertNotIn("PROOF_PASS", result.stdout)
                self.assertIn("unconfirmed", result.stderr)

    def test_guard_failure_prevents_device_operations(self):
        result, events = self.run_runner(GUARD_STATUS="1")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(events, ["guard"])

    def test_invalid_or_ambiguous_tokens_never_restore(self):
        for sets in ("", "not a token", "1234 : Other", "1234 : Local disk image\n5678 : Local disk image", "1234;evil : Local disk image"):
            with self.subTest(sets=sets):
                result, events = self.run_runner(SETS=sets)
                self.assertNotEqual(result.returncode, 0, result.stdout)
                self.assertFalse(any(isinstance(e, list) and e[6:9] == ["shell", "bmgr", "restore"] for e in events))
                self.assertEqual(sum(isinstance(e, list) and e[6:] == ["uninstall", PACKAGE] for e in events), 1)

    def test_failed_backup_or_phase_never_restores(self):
        for env in ({"BACKUP": "Package jp.ydog.kelpi.k02backup with result: Success"},
                    {"BACKUP": "Backup finished with result: Success"},
                    {"BACKUP": "Package jp.ydog.kelpi.k02backup with result: Success\nBackup finished with result: Failure"},
                    {"BACKUP": "Package jp.ydog.kelpi.k02backup with result: Success\nPackage jp.ydog.kelpi.k02backup with result: Failure\nBackup finished with result: Success"},
                    {"BACKUP": "Package jp.ydog.kelpi.k02backup with result: Success\nBackup finished with result: Success\nBackup finished with result: Failure"},
                    {"PHASE_SEED": "SEED_PASS"}, {"PHASE_FRESH": "FRESH_PASS"},
                    {"ADB_STATUS": "1"}):
            with self.subTest(env=env):
                result, events = self.run_runner(**env)
                self.assertNotEqual(result.returncode, 0, result.stdout)
                self.assertFalse(any(isinstance(e, list) and e[6:9] == ["shell", "bmgr", "restore"] for e in events))

    def test_failed_restore_or_verification_never_claims_success(self):
        for env in ({"RESTORE": "restoreFinished: -1"},
                    {"RESTORE": "restoreFinished: 0\nrestoreFinished: -1"},
                    {"RESTORE": "restoreFinished: 0\nrestoreFinished: 0"},
                    {"RESTORE": "restoreFinished: 0 extra"},
                    {"PHASE_VERIFY": "RESTORE_PASS"}):
            with self.subTest(env=env):
                result, _ = self.run_runner(**env)
                self.assertNotEqual(result.returncode, 0, result.stdout)
                self.assertNotIn("PROOF_PASS", result.stdout)

    def test_cleanup_guard_drift_skips_uninstall(self):
        result, events = self.run_runner(SEED_STATUS="7", GUARD_FAIL_AT="2")
        self.assertEqual(result.returncode, 7, result.stdout + result.stderr)
        self.assertFalse(any(isinstance(e, list) and e[6:] == ["uninstall", PACKAGE] for e in events))
        self.assertNotIn("PROOF_PASS", result.stdout)

    def test_cleanup_failure_preserves_existing_failure(self):
        result, events = self.run_runner(SEED_STATUS="7", UNINSTALL_STATUS="9")
        self.assertEqual(result.returncode, 7, result.stdout + result.stderr)
        self.assertTrue(any(isinstance(e, list) and e[6:] == ["uninstall", PACKAGE] for e in events))
        self.assertNotIn("PROOF_PASS", result.stdout)


if __name__ == "__main__":
    unittest.main()
