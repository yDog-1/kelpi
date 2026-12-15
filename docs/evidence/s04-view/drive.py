#!/usr/bin/env python3
"""Drive the installed UI only through ADB input; assert PTY, wire and screen effects."""

import argparse
import hashlib
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from fixture import AUTOMATIC_INPUT, CLOSE, DATA, GRID, RESIZE, Fixture, run, wait_for

PACKAGE = "jp.ydog.kelpi.s04view"
PANE = "Terminal pane"
SHELL = "#854393"
FIRST = "#315AA5"
SECOND = "#258F5D"
ROOT = Path(__file__).resolve().parents[3]


def verify_artifact(apk):
    publication = ROOT / ".terminal-renderer"
    files = {
        "CONNECTBOT-APACHE-2.0.txt": publication,
        "CONNECTBOT-MODIFICATIONS.txt": publication,
        "LIBVTERM-MIT.txt": publication,
        "HERDR-KT-LICENSE.txt": ROOT / "app/src/terminal",
        "HERDR-KT-NOTICE.txt": ROOT / "app/src/terminal",
    }
    with ZipFile(apk) as app, ZipFile(publication / "termlib.aar") as renderer:
        for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64"):
            library = f"{abi}/libjni_cb_term.so"
            assert app.read(f"lib/{library}") == renderer.read(f"jni/{library}"), library
        for name, source in files.items():
            path = f"assets/notices/{name}"
            assert app.read(path) == (source / path).read_bytes(), path
    with apk.open("rb") as artifact:
        print(f"PASS APK native libraries and notices; SHA-256 {hashlib.file_digest(artifact, 'sha256').hexdigest()}", flush=True)


class Device:
    package = PACKAGE
    avd_prefix = "s04view"

    def __init__(self, adb, port, serial, avd):
        if not (1 <= port <= 65535 and port != 5037 and re.fullmatch(r"emulator-\d+", serial)):
            raise SystemExit("Use a nondefault ADB port and a private emulator serial")
        if not avd.startswith(self.avd_prefix):
            raise SystemExit(f"Use a private AVD name starting with {self.avd_prefix}")
        base = [adb, "-H", "127.0.0.1", "-P", str(port)]
        self.args = base + ["-s", serial]
        devices = subprocess.check_output(base + ["devices"], text=True, timeout=10).splitlines()[1:]
        if [line.split() for line in devices if line.strip()] != [[serial, "device"]]:
            raise SystemExit(f"Unexpected devices on the private ADB server: {devices}")
        if self.text("emu", "avd", "name").splitlines() != [avd, "OK"]:
            raise SystemExit("Unexpected AVD name")
        if self.text("shell", "getprop", "sys.boot_completed").strip() != "1":
            raise SystemExit("Wait for the private emulator to boot")
        if self.package in self.text("shell", "pm", "list", "packages", self.package):
            raise SystemExit(f"The private emulator already has {self.package} installed")
        print(f"Private AVD {avd}, API {self.text('shell', 'getprop', 'ro.build.version.sdk').strip()}, "
              f"ABI {self.text('shell', 'getprop', 'ro.product.cpu.abi').strip()}", flush=True)

    def adb(self, *args, **options):
        return run(*self.args, *args, **options)

    def text(self, *args):
        return self.adb(*args, stdout=subprocess.PIPE, text=True).stdout

    def node(self, label):
        dump = f"/data/local/tmp/{self.package}.xml"
        self.adb("shell", "uiautomator", "dump", dump, stdout=subprocess.DEVNULL)
        tree = ET.fromstring(self.text("shell", "cat", dump))
        for node in tree.iter("node"):
            if label in (node.get("text"), node.get("content-desc")):
                return node.attrib
        return None

    def tap(self, label):
        node = wait_for(lambda: self.node(label), f"UI node {label}")
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        self.adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))

    def type(self, text):
        self.adb("shell", "input", "text", text)
        self.key("KEYCODE_ENTER")

    def key(self, name):
        self.adb("shell", "input", "keyevent", name)

    def capture(self, output, name, color):
        path = output / f"{name}.png"

        def visible():
            with path.open("wb") as picture:
                self.adb("exec-out", "screencap", "-p", stdout=picture)
            histogram = subprocess.check_output(
                ["magick", str(path), "-depth", "8", "-format", "%c", "histogram:info:-"],
                text=True, timeout=10,
            )
            return any(int(count) >= 100 for count in re.findall(rf"(\d+):[^\n]*{color}(?:FF)?\b", histogram))

        wait_for(visible, f"{name} rendered its colored terminal cells")
        print(f"PASS screen {name}: {color} cells in {path.name}", flush=True)


def frames(fixture, direction, kind, channel=None):
    return [(line[1], bytes.fromhex(line[3])) for line in fixture.wire()
            if line[0] == direction and line[2] == kind and (channel is None or line[1] == channel)]


def verify(device, fixture, output):
    identity = fixture.identity()
    device.tap("Attach")
    pid = device.text("shell", "pidof", PACKAGE).strip()
    ownership = "PASS Android main-thread ownership and disposed renderer"
    assert ownership in device.text("logcat", "-d", f"--pid={pid}", "-s", "S04Verifier:I")
    print(ownership, flush=True)
    device.tap(PANE)
    device.type("check-shell")
    wait_for(lambda: (fixture.root / "shell-proof").exists(), "typed shell command ran in fixture")
    device.capture(output, "01-shell", SHELL)
    inputs = frames(fixture, "app", DATA)
    channel = inputs[0][0]
    assert b"check-shell\r" in b"".join(body for _, body in inputs), inputs
    print(f"PASS Android key input delivered as DATA on channel {channel}", flush=True)
    device.type("tui")
    start = wait_for(lambda: next((row["start"] for row in fixture.events() if "start" in row), None), "live TUI")
    device.capture(output, "02-tui", FIRST)
    device.key("KEYCODE_DPAD_DOWN")
    wait_for(lambda: {"selection": "SECOND"} in fixture.events(), "TUI accepted Down key")
    device.capture(output, "03-selected", SECOND)

    def grid():
        terminal = fixture.details()
        return terminal["cols"], terminal["rows"]

    before = grid()
    device.tap("Compact")
    local = wait_for(lambda: next((GRID.unpack(body) for _, body in frames(fixture, "app", RESIZE, channel)), None),
                     "layout change emitted viewer RESIZE")
    assert local[0] < before[0], (local, before)
    wait_for(lambda: grid() == local and {"grid": list(local)} in fixture.events(), "PTY took local viewport")
    print(f"PASS UI resize changed live PTY {before} -> {local}", flush=True)

    with fixture.peer(61, 20) as resize_peer:
        peer_grid = (53, 18)
        resize_peer(*peer_grid)
        wait_for(lambda: grid() == peer_grid and {"grid": list(peer_grid)} in fixture.events(), "peer resized the live PTY")
        sent_before_query = frames(fixture, "app", DATA, channel)
        status = b"\x1b[?0n"
        (fixture.root / "ask-terminal").touch()
        wait_for(lambda: (channel, status) in frames(fixture, "app", AUTOMATIC_INPUT), "live TUI query produced kind-6 reply")
        wait_for(lambda: status in b"".join(bytes.fromhex(e["input"]) for e in fixture.events() if "input" in e),
                 "PTY received the Android-generated reply")
        assert frames(fixture, "app", DATA, channel) == sent_before_query
        assert grid() == peer_grid
        assert not frames(fixture, "core", RESIZE, channel), "Core 0.1.23 only announces resize to observers"
        print(f"PASS live TUI got terminal reply kind=6 bytes={status.hex()}; peer kept PTY grid {peer_grid}", flush=True)

        grid_payload = GRID.pack(*peer_grid)
        probe = fixture.root / "resize-probe"
        staged = probe.with_suffix(".pending")
        staged.write_bytes(grid_payload)
        staged.rename(probe)
        (fixture.root / "redraw-terminal").touch()
        wait_for(lambda: (channel, grid_payload) in frames(fixture, "injected", RESIZE), "fixture delivered resize to active SDK stream")
        margin = f"\x1bP1$r1;{peer_grid[0]}s\x1b\\".encode()
        wait_for(lambda: (channel, margin) in frames(fixture, "app", AUTOMATIC_INPUT), "renderer report confirmed the injected grid")
        device.capture(output, "04-remote-grid", SECOND)
        sent_resizes = frames(fixture, "app", RESIZE, channel)
        assert sent_resizes == [(channel, GRID.pack(*local))], sent_resizes
        assert frames(fixture, "app", DATA, channel) == sent_before_query
        assert grid() == peer_grid
        print(f"PASS injected inbound RESIZE applied {peer_grid}, reply bytes={margin.hex()}; no outbound RESIZE or DATA", flush=True)

    device.tap("Detach")
    wait_for(lambda: (channel, b"") in frames(fixture, "core", CLOSE), "Core acknowledged the detach")
    assert fixture.identity() == identity
    assert device.node("Detached") is not None
    wire = len(fixture.wire())
    (fixture.root / "ask-terminal").touch()
    wait_for(lambda: sum(e == {"query": True} for e in fixture.events()) == 2, "query while detached")
    device.tap("Attach")
    device.capture(output, "05-reattached", SECOND)
    device.tap(PANE)
    device.key("KEYCODE_X")
    wait_for(lambda: {"exit": True} in fixture.events(), "reattached view operated same TUI")
    assert [event["start"] for event in fixture.events() if "start" in event] == [start]
    assert fixture.identity() == identity
    assert all(event[1] != channel for event in fixture.wire()[wire:]), fixture.wire()[wire:]
    device.type("check-shell")
    wait_for(lambda: (fixture.root / "shell-proof").read_text().splitlines() == ["ready", "ready"],
             "original shell ran a command after leaving the reattached TUI")
    device.capture(output, "06-back-to-shell", SHELL)
    print(f"PASS detach and reattach preserved terminal {identity[0]}, PID {identity[1]}, "
          f"start ticks {identity[2]} and TUI PID {start}; no old-channel frames", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True)
    parser.add_argument("--port", required=True, type=int)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd", required=True)
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    verify_artifact(args.apk)
    args.output.mkdir()
    device = Device(args.adb, args.port, args.serial, args.avd)
    with tempfile.TemporaryDirectory(prefix="kelpi-s04-fixture-") as path:
        with Fixture(Path(path)).start() as fixture:
            device.adb("install", args.apk)
            endpoint = f"tcp:{fixture.port}"
            try:
                device.adb("reverse", endpoint, endpoint)
                with (fixture.root / "client").open("rb") as key:
                    device.adb("shell", "-T", "run-as", PACKAGE, "sh", "-c",
                               "'umask 077; mkdir -p files && cat > files/client_key'", stdin=key)
                device.adb("shell", "am", "start", "-W", "-n", f"{PACKAGE}/.ProbeActivity",
                           "--es", "port", str(fixture.port), "--es", "user", fixture.user,
                           "--es", "hostKey", fixture.host_key, "--es", "terminal", fixture.terminal)
                verify(device, fixture, args.output)
            finally:
                for name in ("android-wire.jsonl", "tui-events.jsonl", "sshd.log"):
                    source = fixture.root / name
                    if source.exists():
                        (args.output / name).write_bytes(source.read_bytes())
                try:
                    device.adb("reverse", "--remove", endpoint)
                finally:
                    device.adb("uninstall", PACKAGE)


if __name__ == "__main__":
    main()
