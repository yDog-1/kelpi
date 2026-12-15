#!/usr/bin/env python3
"""Replay S05 through the installed Android UI on one leased private emulator."""

import argparse
from contextlib import contextmanager, nullcontext
import fcntl
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import tempfile

from host import LiveFixture, PROMPT, RESPONSE, RESPONSE_PARTS, json_lines, read_bridge, stop, wait_for
from drive import Device, PANE, verify_artifact

UNKNOWN = "Send outcome unknown. It may have been received; it will not be resent automatically."
UNAVAILABLE = "Chat is unavailable for this session. Use the terminal."
FINISHED = "Response finished"
LOCK_ROOT = Path(f"/tmp/kelpi-s05-locks-{os.getuid()}")


class Emulator(Device):
    package = "jp.ydog.kelpi.s05"
    avd_prefix = "s05"

    def launch(self, fixture, host_key):
        output = self.text("shell", "am", "start", "-W", "-n", f"{self.package}/.LiveFixtureActivity",
                           "--ei", "port", str(fixture.port), "--es", "user", fixture.user,
                           "--es", "hostKey", host_key, "--es", "structuredTerminal", fixture.terminal)
        assert "Status: ok" in output, output

    def shows(self, label):
        return wait_for(lambda: self.node(label), f"Android UI shows {label!r}", seconds=20)

    def draft(self, value):
        self.tap("Message")
        self.adb("shell", "input", "text", value.replace(" ", "%s"))
        self.shows(value)
        windows = self.text("shell", "dumpsys", "window", "displays")
        if re.search(r"^\s*InsetsSource .* type=ime .* visible=true\b", windows, re.M):
            self.key("KEYCODE_BACK")

    def screenshot(self, path):
        with path.open("wb") as picture:
            self.adb("exec-out", "screencap", "-p", stdout=picture)


def switch_terminal(device, fixture, address, session_id, screenshot):
    original = fixture.identity_for(address)
    device.tap("Open terminal")
    device.shows(address)
    device.tap(PANE)
    device.type("/session")
    wait_for(lambda: session_id in fixture.read_terminal(address), "terminal input reached the selected Pi")
    device.screenshot(screenshot)
    device.tap("Back to chat")
    device.shows(f"{address} (selected)")
    assert fixture.identity_for(address) == original
    print(f"PASS Android terminal input and switch preserved {address}, PID {original[1]}, "
          f"start ticks {original[2]}, Pi session {session_id}", flush=True)


def verify(device, fixture, output, mode):
    device.shows(fixture.terminal)
    if mode == "complete":
        device.tap(fixture.fallback)
        device.shows(UNAVAILABLE)
        assert device.node("Message") is None and device.node("Send") is None
        switch_terminal(device, fixture, fixture.fallback, fixture.fallback_id, output / "unconfigured-terminal.png")
        device.shows(UNAVAILABLE)
        print("PASS unconfigured Pi offered terminal without a chat composer", flush=True)
    original = fixture.identity()
    device.tap(fixture.terminal)
    device.draft(PROMPT)
    device.tap("Send")
    if mode == "lost-ack":
        wait_for(lambda: (fixture.root / "waiting-to-forward-prompt").exists(), "SSH helper holds the first prompt")
        device.shows("Sending…")
        assert device.node("Reconnect") is None and fixture.model.calls == 0
        print("PASS Android offers no reconnect while the initial send is waiting", flush=True)
        (fixture.root / "hold-prompt").unlink()
        wait_for(lambda: (fixture.root / "dropped-ack").exists(), "SSH helper consumed the original Pi acknowledgment")
        device.shows(UNKNOWN)
        assert device.node(RESPONSE) is None
        device.screenshot(output / "unknown-before-reconnect.png")
        print("PASS Android shows unknown after the SSH helper drops the acknowledgment", flush=True)
    else:
        device.shows("Receiving…")
        device.shows(RESPONSE_PARTS[0])
        assert device.node(RESPONSE) is None
        device.screenshot(output / f"{mode}-streaming.png")
        print(f"PASS [{mode}] Android shows the first structured fragment while the fake model is paused", flush=True)
    assert fixture.model.calls == 1
    fixture.model.release.set()
    if mode == "lost-ack":
        device.tap(fixture.fallback)
        device.shows(UNAVAILABLE)
        assert device.node("Reconnect") is None and device.node(UNKNOWN) is None
        device.tap(fixture.terminal)
        device.shows(UNKNOWN)
        print("PASS Android offers reconnect only on the interrupted structured session", flush=True)
        prompt, = [request for request in fixture.requests() if request["op"] == "prompt-v4"]
        status = {"op": "status", **{field: prompt[field] for field in ("version", "requestId", "token")}}
        query = (json.dumps(status, separators=(",", ":")) + "\n").encode()
        wait_for(lambda: next(read_bridge(fixture.root, query)).startswith(b'{"kind":"settled"'), "original Pi settled")
        wrong_token = fixture.root / "wrong-token"
        wrong_token.touch()
        device.tap("Reconnect")
        wait_for(lambda: (fixture.root / "served-wrong-token").exists(), "SSH helper served a wrong-token settled reply")
        device.shows("Reconnect")
        device.shows(UNKNOWN)
        assert device.node(RESPONSE) is None
        device.screenshot(output / "unknown-after-mismatched-status.png")
        wrong_token.unlink()
        print("PASS mismatched status did not clear unknown or display the reply", flush=True)
        device.tap("Reconnect")
    device.shows(FINISHED)
    device.shows(RESPONSE)
    device.screenshot(output / f"{mode}-chat.png")
    switch_terminal(device, fixture, fixture.terminal, fixture.session_id, output / f"{mode}-terminal.png")
    device.shows(RESPONSE)
    device.tap(fixture.fallback)
    device.shows(UNAVAILABLE)
    assert device.node(RESPONSE) is None
    device.tap(fixture.terminal)
    device.shows(RESPONSE)
    after = fixture.bridge_identity()
    assert fixture.identity() == original
    assert all(after[key] == fixture.initial[key] for key in ("pid", "startTicks", "sessionId"))
    assert after["leafId"] != fixture.initial["leafId"]
    requests = fixture.requests()
    assert [req["op"] for req in requests] == (
        ["identity", "prompt-v4", "status", "status"] if mode == "lost-ack" else ["identity", "prompt-v4"]
    ), requests
    prompt = requests[1]
    assert prompt["version"] == 4 and prompt["priorToken"] is None
    assert prompt["expected"] == fixture.initial and prompt["text"] == PROMPT
    for status in requests[2:]:
        assert status == {"op": "status", **{field: prompt[field] for field in ("version", "requestId", "token")}}
    turns = json_lines(fixture.session_path)
    custom = [turn for turn in turns if turn.get("customType") == "kelpi-s02-prompt"]
    assert len(custom) == fixture.model.calls == 1
    assert custom[0]["details"]["token"] == prompt["token"]
    print(f"PASS [{mode}] one submitted prompt, one Pi token, one model call; "
          f"{len(requests) - 2} bound status requests; no replay or cross-session reply", flush=True)


@contextmanager
def invocation_lock(port, serial):
    LOCK_ROOT.mkdir(mode=0o700, exist_ok=True)
    info = LOCK_ROOT.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise SystemExit(f"Not a private lock directory: {LOCK_ROOT}")
    with (LOCK_ROOT / f"{port}-{serial}.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise SystemExit(f"S05 already owns ADB port {port}, device {serial}") from None
        yield


@contextmanager
def disposable_emulator(args, console):
    adb = [args.adb, "-H", "127.0.0.1", "-P", str(args.port)]
    listed = subprocess.check_output([*adb, "devices"], text=True, timeout=10).splitlines()
    if not listed or listed[0] != "List of devices attached" or any(line.strip() for line in listed[1:]):
        raise SystemExit("Start an empty private ADB server. The replay owns emulator startup and shutdown.")
    env = dict(os.environ, ANDROID_ADB_SERVER_PORT=str(args.port), ADB_SERVER_SOCKET=f"tcp:127.0.0.1:{args.port}")
    command = [args.emulator, "-avd", args.avd, "-ports", f"{console},{console + 1}",
               "-read-only", "-no-snapshot", "-no-window", "-no-audio", "-no-boot-anim",
               "-gpu", "swiftshader_indirect", "-no-metrics"]
    with (args.output / "emulator.log").open("w") as log:
        emulator = subprocess.Popen(command, stdin=subprocess.DEVNULL, stdout=log, stderr=log, env=env)
        try:
            def booted():
                if emulator.poll() is not None:
                    raise RuntimeError(f"Emulator exited before boot. See {log.name}.")
                boot = subprocess.run([*adb, "-s", args.serial, "shell", "getprop", "sys.boot_completed"],
                                      capture_output=True, text=True, timeout=10)
                return boot.returncode == 0 and boot.stdout.strip() == "1"

            wait_for(booted, "supervised emulator boot", seconds=120)
            yield Emulator(args.adb, args.port, args.serial, args.avd)
        finally:
            stop(emulator)


@contextmanager
def installed_app(device, apk):
    packages = device.text("shell", "pm", "list", "packages", "-u", device.package)
    if f"package:{device.package}" in packages.splitlines():
        raise SystemExit(f"The private emulator already has {device.package} installed")
    device.adb("install", "--pkg", device.package, apk)
    try:
        yield
    finally:
        device.adb("uninstall", device.package)


@contextmanager
def fixture_reverse(device, endpoint):
    device.adb("reverse", "--no-rebind", endpoint, endpoint)
    try:
        yield
    finally:
        device.adb("reverse", "--remove", endpoint)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--emulator", required=True)
    parser.add_argument("--port", required=True, type=int)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd", required=True)
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--mode", choices=("complete", "observer", "lost-ack"), action="append")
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
    with invocation_lock(args.port, args.serial):
        verify_artifact(args.apk)
        args.output.mkdir()
        with disposable_emulator(args, console) as device:
            assert device.text("shell", "getprop", "ro.kernel.qemu").strip() == "1"
            replay(device, args)


def replay(device, args):
    with installed_app(device, args.apk):
        try:
            for mode in args.mode or ("complete", "observer", "lost-ack"):
                with tempfile.TemporaryDirectory(prefix="s05-") as root, LiveFixture(Path(root)).start(mode) as fixture:
                    with fixture_reverse(device, f"tcp:{fixture.port}"):
                        replay_case(device, fixture, args.output, mode)
        finally:
            device.adb("shell", "rm", "-f", f"/data/local/tmp/{device.package}.xml")


def replay_case(device, fixture, output, mode):
    try:
        with (fixture.root / "client").open("rb") as key:
            device.adb("shell", "-T", "run-as", device.package, "sh", "-c",
                       "'umask 077; mkdir -p cache && cat > cache/s05-client-key'", stdin=key)
        if mode == "complete":
            device.launch(fixture, fixture.wrong_key)
            device.shows("Fixture host key rejected")
            assert not (fixture.root / "ssh-commands").exists()
            print("PASS wrong SSH pin was rejected before a remote command ran", flush=True)
            device.adb("shell", "am", "force-stop", device.package)
        observer = fixture.observer() if mode != "complete" else nullcontext()
        with observer as sees:
            device.launch(fixture, fixture.host_key)
            verify(device, fixture, output, mode)
            if sees is not None:
                sees(RESPONSE)
                print(f"PASS [{mode}] a second herdr client saw the same response", flush=True)
    except Exception:
        device.screenshot(output / f"{mode}-failure.png")
        raise
    finally:
        device.adb("shell", "am", "force-stop", device.package)


if __name__ == "__main__":
    main()
