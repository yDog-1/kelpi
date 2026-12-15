import json
import subprocess
import tempfile
import unittest
from contextlib import nullcontext
from pathlib import Path
from unittest.mock import patch

import replay


class FakeFixture:
    terminal = "test-terminal"
    session_id = "test-session"

    def __init__(self, root):
        self.root = root
        (root / "ready").write_text(json.dumps({"pid": 123, "session": self.session_id}))
        self.screen = ""

    def identity(self):
        return (self.terminal, 123, "456")

    def bridge_identity(self):
        return {"pid": 123, "startTicks": "456", "sessionId": self.session_id}

    def read_terminal(self, address):
        assert address == self.terminal
        return self.screen


class FakeDevice:
    def __init__(self, fixture, callback=True):
        self.fixture = fixture
        self.callback = callback
        self.actions = []

    def shows(self, label):
        self.actions.append(("shows", label))

    def tap(self, label):
        self.actions.append(("tap", label))

    def type(self, value):
        self.actions.append(("type", value))
        self.fixture.screen = "C03 custom: press x to complete"

    def screenshot(self, path):
        self.actions.append(("screenshot", path.name))

    def adb(self, *args):
        self.actions.append(args)
        if self.callback and args == ("shell", "input", "text", "x"):
            (self.fixture.root / "results.jsonl").write_text(json.dumps(
                {"result": "completed-x", "pid": 123, "session": "test-session"}) + "\n")


def immediate_wait(predicate, label):
    if not predicate():
        raise TimeoutError(label)


class LiveWrapperTest(unittest.TestCase):
    def test_combined_fixture_loads_and_handles_custom_input(self):
        with tempfile.TemporaryDirectory(prefix="kelpi-c03-wrapper-") as temp:
            fixture = replay.Fixture(Path(temp))
            with fixture.start("complete"):
                original = fixture.identity()
                bridge = fixture.bridge_identity()
                replay.host.wait_for(lambda: (fixture.root / "ready").exists(), "custom extension ready")
                ready = json.loads((fixture.root / "ready").read_text())
                self.assertEqual(ready, {"pid": original[1], "session": fixture.session_id})
                self.assertEqual((bridge["pid"], bridge["startTicks"], bridge["sessionId"]),
                                 (original[1], original[2], fixture.session_id))
                replay.host.run(fixture.core, "send", fixture.terminal, "/c03",
                                env=fixture.env, cwd=fixture.root, stdout=subprocess.PIPE)
                replay.host.wait_for(
                    lambda: "C03 custom: press x to complete" in fixture.read_terminal(fixture.terminal),
                    "custom UI through Core",
                )
                self.assertEqual(replay.records(fixture.root), [])
                replay.host.run(fixture.core, "keys", fixture.terminal, "x",
                                env=fixture.env, cwd=fixture.root, stdout=subprocess.PIPE)
                replay.host.wait_for(lambda: len(replay.records(fixture.root)) >= 1, "custom callback")
                self.assertEqual(replay.records(fixture.root), [
                    {"result": "completed-x", "pid": original[1], "session": fixture.session_id},
                ])
                self.assertEqual(fixture.identity(), original)
                after = fixture.bridge_identity()
                self.assertEqual((after["pid"], after["startTicks"], after["sessionId"]),
                                 (original[1], original[2], fixture.session_id))


class ProofTest(unittest.TestCase):
    def test_custom_input_and_return_to_selected_chat(self):
        with tempfile.TemporaryDirectory() as temp:
            fixture = FakeFixture(Path(temp))
            device = FakeDevice(fixture)
            with patch.object(replay.host, "wait_for", immediate_wait):
                replay.verify(device, fixture, Path(temp))
            self.assertIn(("type", "/c03"), device.actions)
            self.assertIn(("shell", "input", "text", "x"), device.actions)
            self.assertIn(("tap", "Back to chat"), device.actions)
            self.assertIn(("shows", "test-terminal (selected)"), device.actions)

    def test_missing_callback_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            fixture = FakeFixture(Path(temp))
            with patch.object(replay.host, "wait_for", immediate_wait), self.assertRaises(TimeoutError):
                replay.verify(FakeDevice(fixture, callback=False), fixture, Path(temp))

    def test_changed_process_is_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            fixture = FakeFixture(Path(temp))
            fixture.bridge_identity = unittest.mock.Mock(side_effect=[
                {"pid": 123, "startTicks": "456", "sessionId": "test-session"},
                {"pid": 999, "startTicks": "456", "sessionId": "test-session"},
            ])
            with patch.object(replay.host, "wait_for", immediate_wait), self.assertRaises(AssertionError):
                replay.verify(FakeDevice(fixture), fixture, Path(temp))

    def test_mode_options_are_rejected_by_cli_before_runtime(self):
        required = ["--adb", "adb", "--emulator", "emulator", "--port", "24668",
                    "--serial", "emulator-24670", "--avd", "s05test", "--apk", "app.apk", "--output", "out"]
        for option in (["--mode", "observer"], ["--mode=observer"], ["--mo", "observer"], ["--m=lost-ack"]):
            with self.subTest(option=option), patch.object(replay.sys, "argv", ["replay.py", *required, *option]), \
                    patch.object(replay.s05, "verify_artifact", side_effect=RuntimeError("reached runtime")):
                with self.assertRaises(SystemExit):
                    replay.main()

    def test_valid_cli_reaches_artifact_check(self):
        args = ["replay.py", "--adb", "adb", "--emulator", "emulator", "--port", "24668",
                "--serial", "emulator-24670", "--avd", "s05test", "--apk", "app.apk", "--output", "out"]
        with patch.object(replay.sys, "argv", args), \
                patch.object(replay.s05, "verify_artifact", side_effect=RuntimeError("reached runtime")):
            with self.assertRaisesRegex(RuntimeError, "reached runtime"):
                replay.main()

    def test_valid_cli_runs_one_complete_case(self):
        with tempfile.TemporaryDirectory() as temp:
            args = ["replay.py", "--adb", "adb", "--emulator", "emulator", "--port", "24668",
                    "--serial", "emulator-24670", "--avd", "s05test", "--apk", "app.apk",
                    "--output", str(Path(temp) / "output")]
            device = unittest.mock.Mock(package="jp.ydog.kelpi.s05")
            device.text.return_value = "1"
            fixture = unittest.mock.Mock(port=1234)
            factory = unittest.mock.Mock()
            factory.start.return_value = nullcontext(fixture)
            with patch.object(replay.sys, "argv", args), \
                    patch.object(replay.s05, "invocation_lock", return_value=nullcontext()), \
                    patch.object(replay.s05, "verify_artifact"), \
                    patch.object(replay.s05, "disposable_emulator", return_value=nullcontext(device)), \
                    patch.object(replay.s05, "installed_app", return_value=nullcontext()), \
                    patch.object(replay.s05, "fixture_reverse", return_value=nullcontext()), \
                    patch.object(replay, "Fixture", return_value=factory), \
                    patch.object(replay, "replay_case") as case:
                replay.main()
            factory.start.assert_called_once_with("complete")
            case.assert_called_once_with(device, fixture, Path(temp) / "output", "complete")
            device.adb.assert_called_once_with("shell", "rm", "-f", "/data/local/tmp/jp.ydog.kelpi.s05.xml")


if __name__ == "__main__":
    unittest.main()
