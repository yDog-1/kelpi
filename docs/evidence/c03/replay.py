#!/usr/bin/env python3
"""Run the C03 custom UI through the disposable S05 Android fixture."""

import argparse
import importlib.util
import json
import re
import sys
import tempfile
import time
from pathlib import Path
from unittest.mock import patch

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "s05"))
sys.path.insert(0, str(HERE.parent / "s04-view"))
import host

spec = importlib.util.spec_from_file_location("s05_replay", HERE.parent / "s05" / "replay.py")
s05 = importlib.util.module_from_spec(spec)
spec.loader.exec_module(s05)


class Fixture(host.LiveFixture):
    def start_pi(self, name, configured):
        if not configured:
            return super().start_pi(name, configured)
        wrapper = self.root / "c03-wrapper.ts"
        wrapper.write_text(
            f"import bridge from {json.dumps(str(host.BRIDGE))};\n"
            f"import custom from {json.dumps(str(HERE / 'fixture.ts'))};\n"
            "export default function (pi: Parameters<typeof bridge>[0]) { bridge(pi); custom(pi); }\n"
        )
        with patch.object(host, "BRIDGE", wrapper):
            return super().start_pi(name, configured)


def records(root):
    path = root / "results.jsonl"
    return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []


def verify(device, fixture, output):
    original = fixture.identity()
    initial = fixture.bridge_identity()
    assert (initial["pid"], initial["startTicks"], initial["sessionId"]) == (original[1], original[2], fixture.session_id)
    host.wait_for(lambda: (fixture.root / "ready").exists(), "custom extension ready")
    ready = json.loads((fixture.root / "ready").read_text())
    assert ready == {"pid": original[1], "session": fixture.session_id}
    device.shows(fixture.terminal)
    device.tap(fixture.terminal)
    device.tap("Open terminal")
    device.shows(fixture.terminal)
    device.tap(s05.PANE)
    device.type("/c03")
    host.wait_for(lambda: "C03 custom: press x to complete" in fixture.read_terminal(fixture.terminal),
                  "custom UI reached the selected terminal")
    assert records(fixture.root) == []
    device.adb("shell", "input", "text", "z")
    time.sleep(1)
    assert records(fixture.root) == []
    assert "C03 custom: press x to complete" in fixture.read_terminal(fixture.terminal)
    time.sleep(2)
    device.screenshot(output / "custom-ui.png")
    device.adb("shell", "input", "text", "x")
    host.wait_for(lambda: len(records(fixture.root)) >= 1, "custom callback")
    assert records(fixture.root) == [{"result": "completed-x", "pid": original[1], "session": fixture.session_id}]
    device.tap("Back to chat")
    device.shows(f"{fixture.terminal} (selected)")
    assert fixture.identity() == original
    after = fixture.bridge_identity()
    assert all(after[key] == initial[key] for key in ("pid", "startTicks", "sessionId"))
    assert records(fixture.root) == [{"result": "completed-x", "pid": original[1], "session": fixture.session_id}]
    print("PASS Android terminal input completed the custom callback on the original Pi; returned to chat", flush=True)


def replay_case(device, fixture, output, mode):
    try:
        with (fixture.root / "client").open("rb") as key:
            device.adb("shell", "-T", "run-as", device.package, "sh", "-c",
                       "'umask 077; mkdir -p cache && cat > cache/s05-client-key'", stdin=key)
        device.launch(fixture, fixture.host_key)
        verify(device, fixture, output)
    except Exception:
        device.screenshot(output / "failure.png")
        raise
    finally:
        device.adb("shell", "am", "force-stop", device.package)


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--emulator", required=True)
    parser.add_argument("--port", required=True, type=int)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd", required=True)
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if not __debug__:
        raise SystemExit("Run without Python optimization")
    serial = re.fullmatch(r"emulator-([1-9][0-9]{3,4})", args.serial)
    console = int(serial[1]) if serial else 0
    if not 5586 <= console <= 65534 or console % 2:
        parser.error("Use an even emulator console port from 5586 through 65534")
    if not 1 <= args.port <= 65535 or args.port in (5037, console, console + 1):
        parser.error("Use a separate nondefault local ADB server port")
    if not re.fullmatch(r"s05[\w.-]+", args.avd, re.ASCII):
        parser.error("Use a disposable AVD name starting with s05")
    with s05.invocation_lock(args.port, args.serial):
        s05.verify_artifact(args.apk)
        args.output.mkdir()
        with s05.disposable_emulator(args, console) as device:
            assert device.text("shell", "getprop", "ro.kernel.qemu").strip() == "1"
            with s05.installed_app(device, args.apk):
                try:
                    with tempfile.TemporaryDirectory(prefix="s05-") as root, Fixture(Path(root)).start("complete") as fixture:
                        with s05.fixture_reverse(device, f"tcp:{fixture.port}"):
                            replay_case(device, fixture, args.output, "complete")
                finally:
                    device.adb("shell", "rm", "-f", f"/data/local/tmp/{device.package}.xml")


if __name__ == "__main__":
    main()
