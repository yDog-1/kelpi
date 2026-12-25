import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


CHECKER = Path(__file__).with_name("check-bridge-audit.py")


class BridgeAuditTest(unittest.TestCase):
    def run_audit(self, contents, attest=False):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "request-ops"
            if contents is not None:
                path.write_bytes(contents)
            command = [sys.executable, str(CHECKER), str(path)]
            if attest:
                command.append("--attest-complete")
            return subprocess.run(command, capture_output=True, text=True, check=False)

    def assert_result(self, contents, code, label, attest=False):
        result = self.run_audit(contents, attest)
        self.assertEqual(result.returncode, code, result.stdout + result.stderr)
        self.assertEqual(result.stdout.splitlines()[0], label)
        return result.stdout + result.stderr

    def test_one_prompt_with_status_polling(self):
        for raw in (b"prompt-v4\n", b"status\nprompt-v4\nstatus\nstatus\n"):
            with self.subTest(raw=raw):
                self.assert_result(raw, 0, "PASS", attest=True)
                self.assert_result(raw, 2, "UNVERIFIED")

    def test_duplicate_dispatch_fails_even_without_attestation(self):
        raw = b"prompt-v4\nstatus\nprompt-v4\n"
        for attest in (False, True):
            with self.subTest(attest=attest):
                output = self.assert_result(raw, 1, "FAIL", attest)
                self.assertIn("prompt-v4: 2", output)

    def test_missing_or_absent_prompt_is_unverified(self):
        for raw in (None, b"", b"status\n"):
            with self.subTest(raw=raw):
                self.assert_result(raw, 2, "UNVERIFIED", attest=True)

    def test_malformed_bytes_are_unverified_and_not_echoed(self):
        for raw in (
            b"prompt-v4", b"prompt-v4\r\n", b"\n", b"status\nprompt-v4\n\n",
            b"prompt-v4\nsecret\n", b"prompt-v4\nprompt-v4\nsecret\n", b"\xff\n",
        ):
            with self.subTest(raw=raw):
                output = self.assert_result(raw, 2, "UNVERIFIED", attest=True)
                self.assertNotIn("secret", output)

    def test_no_argument_reports_usage_error(self):
        result = subprocess.run([sys.executable, str(CHECKER)], capture_output=True, text=True, check=False)
        self.assertEqual(result.returncode, 2)
        self.assertIn("usage:", result.stderr)


if __name__ == "__main__":
    unittest.main()
