#!/usr/bin/env python3
"""Replay the native Inbox on a clean, private API 36 emulator with a tall portrait screen."""
import argparse
import re
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path
from uuid import uuid4

PACKAGE = "jp.ydog.kelpi.fixture"
ACTIVITY = f"{PACKAGE}/jp.ydog.kelpi.inbox.InboxFixtureActivity"
APK = Path("app/build/outputs/apk/fixture/app-fixture.apk")
EDITOR = "android.widget.EditText"
OMIT = "Omit Cedar from snapshot"
RESTORE = "Restore Cedar to snapshot"
ROWS = {
    "Atlas": "Needs you",
    "Birch": "Done",
    "Cedar": "Working",
    "Dune": "Idle",
    "Elm": "Unknown",
    "Fjord": "Unknown · Stale snapshot",
}
HEADINGS = ["Needs you", "Done", "Working", "Idle", "Unknown"]


def replay(adb, port, serial, avd):
    if not __debug__:
        raise SystemExit("Inbox replay requires assertions. Remove -O and unset PYTHONOPTIMIZE.")
    base = [adb, "-H", "127.0.0.1", "-P", str(port), "-s", serial]
    dump = f"/data/local/tmp/kelpi-inbox-{uuid4().hex}.xml"

    def run(*args):
        return subprocess.check_output(base + list(args), text=True, timeout=30)

    def tree():
        run("shell", "uiautomator", "dump", dump)
        nodes = list(ET.fromstring(run("shell", "cat", dump)).iter("node"))
        assert any(node.get("package") == PACKAGE for node in nodes), "Inbox fixture not in foreground"
        return nodes

    def find(nodes, **attrs):
        return next((node for node in nodes if all(node.get(k) == v for k, v in attrs.items())), None)

    def tap(text=None, **attrs):
        if text is not None:
            attrs["text"] = text
        node = find(tree(), **attrs)
        assert node is not None, f"Nothing to tap: {attrs}"
        left, top, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
        run("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))

    def inbox(expected_rows, expected_headings):
        nodes = tree()
        assert find(nodes, text="Inbox") is not None
        rows = []
        headings = []
        sequence = []
        row_content = {child for row in nodes if row.get("clickable") == "true" for child in row.iter("node")}
        for node in nodes:
            if node.get("clickable") == "true":
                labels = [child.get("text") for child in node.iter("node") if child.get("text")]
                if labels and labels[0] not in (OMIT, RESTORE):
                    rows.append(tuple(labels))
                    sequence.append(labels[0])
            elif node.get("text") in HEADINGS and node not in row_content:
                headings.append(node.get("text"))
                sequence.append(node.get("text"))
        assert rows == list(expected_rows.items()), rows
        assert headings == expected_headings, headings
        expected_sequence = []
        for heading in expected_headings:
            expected_sequence.append(heading)
            expected_sequence.extend(name for name, label in expected_rows.items() if label.split(" · ")[0] == heading)
        assert sequence == expected_sequence, sequence

    def open_agent(name, terminal, draft=""):
        tap(name)
        nodes = tree()
        assert find(nodes, text="Chat") is not None
        assert find(nodes, text=terminal) is not None, f"{name} did not open {terminal}"
        editor = find(nodes, **{"class": EDITOR, "enabled": "true"})
        assert editor is not None, "Chat draft editor not ready"
        assert editor.get("text") == draft, editor.attrib

    def write_draft(text):
        tap(**{"class": EDITOR})
        run("shell", "input", "text", text)
        nodes = tree()
        assert find(nodes, **{"class": EDITOR, "text": text}) is not None
        windows = run("shell", "dumpsys", "window", "displays")
        if re.search(r"^\s*InsetsSource .* type=ime .* visible=true\b", windows, re.M):
            run("shell", "input", "keyevent", "KEYCODE_BACK")

    def installed():
        return f"package:{PACKAGE}" in run("shell", "pm", "list", "packages", PACKAGE).splitlines()

    assert run("emu", "avd", "name").splitlines()[0] == avd, "Wrong AVD"
    assert run("shell", "getprop", "ro.kernel.qemu").strip() == "1", "Not an emulator"
    assert not installed(), "Refusing to replace an installed fixture"
    install_result = run("install", str(APK))
    assert install_result.strip().endswith("Success"), install_result
    try:
        launcher = ["-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER"]
        activities = run("shell", "cmd", "package", "query-activities", "--components", *launcher, "-p", PACKAGE)
        assert ACTIVITY in activities, activities
        launched = run("shell", "am", "start", "-W", *launcher, "-n", ACTIVITY)
        assert "Status: ok" in launched, launched
        inbox(ROWS, HEADINGS)
        tap(OMIT)
        inbox({name: label for name, label in ROWS.items() if name != "Cedar"},
              [label for label in HEADINGS if label != "Working"])
        tap(RESTORE)
        inbox(ROWS, HEADINGS)

        open_agent("Atlas", "debug:chat")
        write_draft("atlasdraft")
        tap("Back to Inbox")
        open_agent("Birch", "debug:other")
        write_draft("birchdraft")
        tap("Back to Inbox")
        open_agent("Fjord", "debug:fjord")
        run("shell", "input", "keyevent", "KEYCODE_BACK")
        open_agent("Atlas", "debug:chat", "atlasdraft")
        tap("Back to Inbox")
        open_agent("Birch", "debug:other", "birchdraft")
        print("PASS: priority groups, stale and absent status, omission, chat identity, isolated drafts")
    finally:
        try:
            run("shell", "rm", "-f", dump)
        finally:
            uninstall_result = run("uninstall", PACKAGE)
            assert uninstall_result.strip() == "Success", uninstall_result
            assert not installed(), "Fixture remained installed"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("adb")
    parser.add_argument("port", type=int)
    parser.add_argument("serial")
    parser.add_argument("avd")
    args = parser.parse_args()
    serial = re.fullmatch(r"emulator-([1-9][0-9]{0,4})", args.serial)
    if not serial or int(serial[1]) > 65535 or not (1 <= args.port <= 65535 and args.port != 5037):
        parser.error("Specify a private local ADB port and an emulator-<numeric console port> serial.")
    replay(args.adb, args.port, args.serial, args.avd)
