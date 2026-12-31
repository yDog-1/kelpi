#!/usr/bin/env python3
"""Drive the photo picker in the isolated #176 Android fixture."""

import base64
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
PACKAGE = "jp.ydog.kelpi.fixture"
ACTIVITY = f"{PACKAGE}/jp.ydog.kelpi.terminalfixture.TerminalComposerFixtureActivity"
APK = ROOT / "app/build/outputs/apk/fixture/app-fixture.apk"
DUMP = "/data/local/tmp/kelpi-image-picker.xml"
MEDIA = "content://media/external_primary/images/media"
PHOTO = "KelpiSynthetic176.png"
PORTS = {"image-a": 18176, "image-b": 18177, "unsupported": 18178, "lost-reply": 18179}
PNG = re.search(r'^PIXEL = "([^"]+)"', (Path(__file__).with_name("probe.py")).read_text(), re.M)[1]


def wait_for(check, timeout=20):
    until = time.monotonic() + timeout
    while time.monotonic() < until:
        if result := check():
            return result
        time.sleep(0.2)
    raise AssertionError(f"Timed out: {check.__name__}")


class Android:
    def __init__(self):
        # Run only under isolated-android.sh. Refuse even a matching serial on a shared network.
        links = subprocess.check_output(["ip", "-o", "link", "show"], text=True)
        assert len(links.splitlines()) == 1 and ": lo:" in links
        self.serial = os.environ["ANDROID_SERIAL"]
        assert re.fullmatch(r"emulator-[0-9]+", self.serial)
        port = int(os.environ["ANDROID_ADB_SERVER_PORT"])
        assert port != 5037 and os.environ["ADB_SERVER_SOCKET"] == f"tcp:127.0.0.1:{port}"
        self.adb = [str(Path(os.environ["ANDROID_HOME"]) / "platform-tools/adb"), "-H", "127.0.0.1", "-P", str(port)]
        devices = subprocess.check_output(self.adb + ["devices"], text=True, timeout=10).splitlines()[1:]
        assert [line.split() for line in devices if line.strip()] == [[self.serial, "device"]]
        self.adb += ["-s", self.serial]
        assert self.run("emu", "avd", "name").splitlines()[0] == os.environ["KELPI_176_AVD"]
        assert self.run("shell", "getprop", "ro.kernel.qemu").strip() == "1"
        assert self.run("shell", "getprop", "ro.build.version.sdk").strip() == "36"
        assert not self.run("shell", "pm", "list", "packages", "-u", "jp.ydog.kelpi").strip()
        assert not self.run("reverse", "--list").strip()

    def run(self, *args):
        return subprocess.check_output(self.adb + list(args), text=True, timeout=25)

    def import_synthetic_photo(self):
        self.run("shell", "content", "insert", "--uri", MEDIA, "--bind", f"_display_name:s:{PHOTO}",
                 "--bind", "mime_type:s:image/png", "--bind", "relative_path:s:Pictures/", "--bind", "is_pending:i:1")
        query = self.run("shell", "content", "query", "--uri", MEDIA + "?includePending=1", "--projection", "_id:_display_name")
        match = re.fullmatch(rf"Row: 0 _id=(\d+), _display_name={re.escape(PHOTO)}\s*", query)
        assert match, query
        uri = f"{MEDIA}/{match[1]}"
        subprocess.run(self.adb + ["shell", "-T", "content", "write", "--uri", uri],
                       input=base64.b64decode(PNG), check=True, timeout=10)
        self.run("shell", "content", "update", "--uri", uri, "--bind", "is_pending:i:0")
        stored = subprocess.check_output(self.adb + ["exec-out", "content", "read", "--uri", uri], timeout=10)
        assert stored == base64.b64decode(PNG), "MediaStore did not preserve the synthetic PNG"

    def nodes(self):
        def fresh_hierarchy():
            result = self.run("shell", "uiautomator", "dump", DUMP)
            if "dumped" in result and DUMP in result:
                return self.run("exec-out", "cat", DUMP)
            return None

        return list(ET.fromstring(wait_for(fresh_hierarchy)).iter("node"))

    def find(self, label, *, enabled=None):
        def lookup():
            return [n for n in self.nodes() if label in (n.get("text"), n.get("content-desc"))
                    and (enabled is None or n.get("enabled") == enabled)]

        lookup.__name__ = label
        return wait_for(lookup)[0]

    def tap_node(self, node):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        self.run("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))

    def tap(self, label):
        self.tap_node(self.find(label, enabled="true"))

    def absent(self, label):
        nodes = self.nodes()
        assert not any(label in (n.get("text"), n.get("content-desc")) for n in nodes), label

    def type_text(self, field, value):
        self.tap(field)
        self.run("shell", "input", "text", value)
        self.run("shell", "input", "keyevent", "4")

    def choose(self, *, cancel=False):
        self.tap("Choose image")

        def picker():
            return [n for n in self.nodes() if n.get("resource-id", "").endswith(":id/icon_thumbnail")]

        thumbnails = wait_for(picker)
        assert len(thumbnails) == 1, [(n.get("resource-id"), n.get("content-desc")) for n in thumbnails]
        if cancel:
            self.run("shell", "input", "keyevent", "4")
            self.find("Choose image", enabled="true")
        else:
            self.tap_node(thumbnails[0])
            self.find("Remove image", enabled="true")


def events(path):
    return [json.loads(line) for line in path.read_text().splitlines(keepends=True) if line.endswith("\n")]


def replay(android, log):
    def model_requests():
        return [item for item in events(log) if item["event"] == "model-request"]

    def image_payloads():
        latest = {(e["target"], e["connection"]): e["imagePayloads"] for e in events(log) if e["event"] == "frames"}
        return sorted(target for (target, _), count in latest.items() for _ in range(count))

    def assert_no_images():
        assert not image_payloads() and not model_requests(), log.read_text()

    android.run("shell", "am", "start", "-W", "-n", ACTIVITY)
    android.tap("Open composer")
    android.choose(cancel=True)
    android.choose()
    android.tap("Remove image")
    android.find("Choose image", enabled="true")
    assert_no_images()

    android.choose()
    android.tap("B")
    android.find("Image target changed. Reopen the composer to select an image.")
    android.absent("Send image")
    android.tap("A")
    android.absent("Send image")
    android.tap("Cancel")
    assert_no_images()

    android.tap("Open composer")
    android.choose()
    android.tap("Disconnect")
    android.find("Reconnect")
    android.tap("Reconnect")
    android.absent("Send image")
    android.tap("Cancel")
    assert_no_images()

    android.tap("Unsupported")
    android.tap("Open composer")
    android.find("Image sending unavailable")
    android.absent("Choose image")
    android.absent("Send image")
    android.type_text("Text", "TextPaste176")
    android.tap("Paste")
    android.find("Text sink: Unsupported: TextPaste176")
    assert_no_images()

    android.tap("B")
    android.tap("Open composer")
    android.choose()
    android.type_text("Caption (optional)", "SyntheticCaption176")
    assert_no_images()
    android.tap("Send image")
    android.find("Image sent. Reopen the composer to select another image.")
    assert image_payloads() == ["image-b"], log.read_text()
    first = model_requests()
    assert len(first) == 1 and first[0]["target"] == "image-b" and first[0]["caption"] == "SyntheticCaption176", first
    assert first[0]["png"] == PNG, first
    android.tap("Cancel")
    android.find("Text sink: Unsupported: TextPaste176")

    android.tap("Lost reply")
    android.tap("Open composer")
    android.type_text("Text", "PreservedDraft176")
    android.choose()
    android.tap("Send image")
    android.find("Image delivery could not be confirmed. Check the original Pi; this image cannot be resent here.")
    android.tap_node(android.find("Send image"))
    assert image_payloads() == ["image-b", "lost-reply"], log.read_text()
    android.tap("Back to text")
    android.find("PreservedDraft176")
    android.tap("Cancel")
    android.tap("Disconnect")
    android.tap("Reconnect")
    android.tap("Open composer")
    android.tap("Cancel")
    assert image_payloads() == ["image-b", "lost-reply"], log.read_text()
    assert [x["target"] for x in model_requests()] == ["image-b", "lost-reply"], model_requests()
    assert model_requests()[-1]["png"] == PNG
    android.find("Text sink: Unsupported: TextPaste176")
    return [(target, image_payloads().count(target), sum(e["target"] == target for e in model_requests())) for target in PORTS]


def main():
    if not __debug__:
        raise SystemExit("Run the replay with Python assertions enabled")
    android = Android()
    with tempfile.TemporaryDirectory(prefix="kelpi-176-replay-") as directory:
        work = Path(directory)
        log = work / "events.jsonl"
        with log.open("w") as output, subprocess.Popen(
            ["node", str(ROOT / "host/pi/image-fixture-runner.mjs")], stdout=output, stdin=subprocess.DEVNULL, cwd=ROOT
        ) as runner:
            try:
                def ready():
                    assert runner.poll() is None, log.read_text()
                    return next((e["endpoints"] for e in events(log) if e["event"] == "ready"), None)

                endpoints = wait_for(ready)
                assert set(endpoints) == set(PORTS), endpoints
                for target, endpoint in endpoints.items():
                    assert endpoint["host"] == "127.0.0.1"
                    android.run("reverse", f"tcp:{PORTS[target]}", f"tcp:{int(endpoint['port'])}")
                android.run("install", "--no-streaming", str(APK))
                android.import_synthetic_photo()
                counts = replay(android, log)
            except (AssertionError, ET.ParseError, subprocess.SubprocessError):
                print(log.read_text(), file=sys.stderr)
                for n in android.nodes():
                    if any(n.get(k) for k in ("text", "content-desc", "resource-id")):
                        print({k: n.get(k) for k in ("text", "content-desc", "resource-id", "enabled")}, file=sys.stderr)
                raise
            finally:
                if runner.poll() is None:
                    runner.terminate()
                    try:
                        runner.wait(timeout=15)
                    except subprocess.TimeoutExpired:
                        runner.kill()
                        raise
            assert runner.returncode == 143, f"Runner did not shut down cleanly: {runner.returncode}\n{log.read_text()}"
    print("PASS: picker cancellation, removal, switch, reconnect, unsupported target, explicit image, lost reply, text paste")
    for target, frames, requests in counts:
        print(f"{target}: image frames={frames}, model requests={requests}")


if __name__ == "__main__":
    main()
