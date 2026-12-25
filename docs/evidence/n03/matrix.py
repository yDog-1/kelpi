"""Capture one six-event group inside the disposable N03 namespace. Review PNGs manually."""

import argparse
import os
from pathlib import Path
import re
import subprocess
from time import sleep
import xml.etree.ElementTree as ET

PACKAGE = "jp.ydog.kelpi.fixture"
ACTIVITY = PACKAGE + "/jp.ydog.kelpi.notificationfixture.NotificationFixtureActivity"
EVENTS = ("Task completed", "Input needed", "Processing interrupted",
          "Session ended", "Terminal bell", "Terminal notification")
ADB = [os.environ["ANDROID_HOME"] + "/platform-tools/adb", "-H", "127.0.0.1", "-P", "15758"]
DEVICE = ADB + ["-s", "emulator-5610"]


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def run(*args):
    return subprocess.check_output(args, timeout=20, text=True).strip()


def shell(command):
    return run(*DEVICE, "shell", command)


def owned():
    host = os.environ["N03_HOST_NAMESPACES"].split()
    here = [os.readlink("/proc/self/ns/" + ns) for ns in ("user", "mnt", "net")]
    require(len(host) == 3 and not set(host).intersection(here), "shared namespace")
    require(len(run("ip", "-o", "link").splitlines()) == 1 and not run("ip", "route")
            and not run("ip", "-6", "route"), "not loopback-only")
    require(run(*ADB, "devices").splitlines()[1:] == ["emulator-5610\tdevice"], "transport")
    require(run(*DEVICE, "emu", "avd", "name").splitlines() == ["n03-disposable", "OK"], "AVD")
    require(shell("getprop ro.kernel.qemu") == "1" and shell("getprop ro.build.version.sdk") == "36"
            and shell("cat /proc/sys/kernel/random/boot_id") == os.environ["N03_BOOT_ID"], "guest")


def ui():
    shell("uiautomator dump /sdcard/n03.xml")
    return list(ET.fromstring(run(*DEVICE, "exec-out", "cat", "/sdcard/n03.xml")).iter("node"))


def tap(nodes, label, package=PACKAGE):
    matches = [n for n in nodes if n.get("package") == package and n.get("enabled") == "true"
               and label in (n.get("text"), n.get("content-desc"))]
    require(len(matches) == 1, f"missing or ambiguous: {label}")
    x, y, right, bottom = map(int, re.findall(r"-?\d+", matches[0].get("bounds")))
    require(0 <= x < right <= 1080 and 50 <= y < bottom <= 1820, "target clipped")
    shell(f"input tap {(x + right) // 2} {(y + bottom) // 2}")


def fixture(nodes, *labels):
    texts = {n.get("text") for n in nodes if n.get("package") == PACKAGE}
    require(set(labels) <= texts, (labels, texts))


def locked(value):
    require(f"deviceLocked={value}," in shell("dumpsys trust"), f"expected locked={value}")


def active():
    return [k for k in shell("cmd notification list").splitlines() if f"|{PACKAGE}|" in k]


def capture(path, name):
    with (path / (name + ".png")).open("xb") as out:
        subprocess.run([*DEVICE, "exec-out", "screencap", "-p"], stdout=out, check=True, timeout=15)


def record(path, event, mode, private):
    owned()
    locked(0)
    path.mkdir()
    shell(f"am force-stop {PACKAGE}")
    require(not active(), "preceding notification still active")
    shell(f"am start -W -n {ACTIVITY}")
    nodes = ui()
    disclosure = "Disclosure: " + mode
    if not any(n.get("text") == disclosure for n in nodes):
        tap(nodes, "Notification settings")
        tap(ui(), "Generic activity" if mode == "Hidden" else "Event kind")
        tap(ui(), "Done")
        nodes = ui()
    fixture(nodes, disclosure, "Setting loaded")
    tap(nodes, "Post " + event)
    status = f"Submitted: {event}. Display is not confirmed."
    fixture(ui(), disclosure, status)
    require(len(active()) == 1, "expected one active notification")
    capture(path, "submitted")
    print(path, disclosure, status, flush=True)

    if private == "0":
        shell("cmd statusbar expand-notifications")
        nodes = ui()
        capture(path, "shade-first")
        tap(nodes, "Collapse", "com.android.systemui")
        sleep(.7)
        capture(path, "shade-second")
        shell("cmd statusbar collapse")
        sleep(.5)

    shell("input keyevent KEYCODE_SLEEP")
    sleep(.7)
    shell("input keyevent KEYCODE_WAKEUP")
    sleep(1.2)
    locked(1)
    settings = [shell("settings get secure lock_screen_" + key)
                for key in ("show_notifications", "allow_private_notifications")]
    require(settings == ["1", private], settings)
    capture(path, "locked")
    locked(1)
    print(path, "locked=1 show,private=", settings, flush=True)
    shell("input swipe 540 1580 540 350 350")
    sleep(.6)
    shell("input text 2468")
    shell("input keyevent ENTER")
    sleep(.8)
    locked(0)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["Hidden", "Content"])
    parser.add_argument("private", choices=["0", "1"])
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    owned()
    args.output.mkdir()
    shell("settings put secure lock_screen_allow_private_notifications " + args.private)
    for number, event in enumerate(EVENTS, 1):
        record(args.output / str(number), event, args.mode, args.private)
