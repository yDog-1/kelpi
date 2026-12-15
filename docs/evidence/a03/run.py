#!/usr/bin/env python3
"""Run the A03 probe against two isolated A02 fixtures on a private emulator."""
import json
import os
from pathlib import Path
import subprocess
import sys
import time

from proxy import Proxy, controller

ROOT = Path(__file__).resolve().parents[3]
PACKAGE = "jp.ydog.kelpi.a03"


def cleanup(adb, fixtures, proxy, control):
    errors = []

    def attempt(label, action):
        try:
            action()
        except Exception as failure:
            errors.append(f"{label}: {failure}")

    if control:
        attempt("controller shutdown", control.shutdown)
        attempt("controller close", control.server_close)
    if proxy:
        attempt("proxy close", proxy.close)

    def adb_cleanup(args):
        result = subprocess.run(adb + args, timeout=10, text=True, capture_output=True, check=True)
        if args[0] == "uninstall" and result.stdout.strip() != "Success":
            raise RuntimeError(f"unexpected uninstall result: {result.stdout.strip()} {result.stderr.strip()}")

    attempt("wake emulator", lambda: adb_cleanup(["shell", "input", "keyevent", "KEYCODE_WAKEUP"]))
    attempt("uninstall probe", lambda: adb_cleanup(["uninstall", PACKAGE]))

    def stop_fixture(process):
        process.terminate()
        try:
            process.wait(timeout=25)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=5)

    for index, item in enumerate(fixtures, 1):
        process = item[0] if isinstance(item, tuple) else item
        attempt(f"fixture {index}", lambda: stop_fixture(process))
    return errors


def main():
    if len(sys.argv) not in (3, 4) or not sys.argv[1].startswith("emulator-"):
        raise SystemExit("Usage: run.py emulator-SERIAL APK [normal|no-cut|no-restore]")
    if not os.environ.get("ANDROID_ADB_SERVER_PORT"):
        raise SystemExit("Set ANDROID_ADB_SERVER_PORT to a private ADB server")
    serial, apk = sys.argv[1:3]
    mode = sys.argv[3] if len(sys.argv) == 4 else "normal"
    if mode not in ("normal", "no-cut", "no-restore"):
        raise SystemExit("Unknown control mode")
    adb = ["adb", "-s", serial]
    fixtures = []
    proxy = control = None
    try:
        subprocess.run(adb + ["wait-for-device"], check=True, timeout=120)
        subprocess.run(adb + ["install", "-r", apk], check=True, stdout=subprocess.DEVNULL)
        for i in (1, 2):
            process = subprocess.Popen([sys.executable, str(ROOT / "docs/evidence/a02/fixture.py")],
                                       stdout=subprocess.PIPE, text=True)
            fixtures.append(process)
            record = json.loads(process.stdout.readline())
            with open(record["clientKey"], "rb") as key:
                subprocess.run(adb + ["shell", "-T", f"run-as {PACKAGE} sh -c 'mkdir -p files; umask 077; cat > files/client_key{i}'"], stdin=key, check=True)
            fixtures[-1] = (process, record)
        proxy = Proxy(fixtures[0][1]["port"], mode)
        control = controller(proxy)
        # OpenSSH may penalize the fixture's readiness connection briefly.
        time.sleep(2)
        arguments = []
        for i, (_, record) in enumerate(fixtures, 1):
            for name, value in (("port", proxy.port if i == 1 else record["port"]), ("user", record["user"]),
                                ("hostKey", record["hostKey"]), ("command", record["command"]),
                                ("terminal", record["terminal"])):
                arguments.extend(["-e", f"{name}{i}", str(value)])
        arguments.extend(["-e", "controlPort", str(control.server_address[1])])
        run = subprocess.run(adb + ["shell", "am", "instrument", "-w", "-r"] + arguments +
                             [f"{PACKAGE}/.ProbeInstrumentation"], text=True, timeout=90, capture_output=True)
        output = run.stdout
        print(output, end="")
        print(run.stderr, end="", file=sys.stderr)
        with proxy.lock:
            events = list(proxy.events)
        print(f"PROXY_EVENTS: {events}")
        stages = [line.removeprefix("INSTRUMENTATION_STATUS: stage=") for line in output.splitlines()
                  if line.startswith("INSTRUMENTATION_STATUS: stage=")]
        common = [f"{stage}: both original sessions returned their terminals"
                  for stage in ("foreground", "home", "screen_off")]
        if mode == "no-cut":
            expected_stages = common + ["proxy cut:skipped"]
            valid_events = events == ["cut skipped"]
            expected = "original endpoint 1 unexpectedly succeeded"
        else:
            cut_events = [event for event in events if event.startswith("cut shutdown=")]
            valid_cut = len(cut_events) == 1 and int(cut_events[0].split("=")[1]) > 0
            count = cut_events[0].split("=")[1] if valid_cut else "0"
            expected_stages = common + [f"proxy cut:{count}", "cut: original endpoint 1 failed",
                                        "cut: original endpoint 2 succeeded", "restore requested"]
            if mode == "normal":
                expected_stages += ["restore: fresh endpoint 1 succeeded"]
                valid_events = valid_cut and events == [cut_events[0], "restore allowed=True"]
                expected = "result=A03_RECOVERY_PASS"
            else:
                valid_events = (valid_cut and len(events) >= 3 and events[:2] ==
                                [cut_events[0], "restore allowed=False"] and all(e == "rejected" for e in events[2:]))
                expected = "fresh endpoint 1 SSH connection failed"
                valid_events = (valid_events and "SshTransportException$ConnectionFailed" in output and
                                ("SocketException: Connection reset" in output or
                                 "JSchException: connection is closed by foreign host" in output))
            valid_events = valid_events and "INSTRUMENTATION_STATUS: original_error=" in output
        code = "INSTRUMENTATION_CODE: -1" if mode == "normal" else "INSTRUMENTATION_CODE: 0"
        if run.returncode or stages != expected_stages or not valid_events or expected not in output or code not in output:
            raise SystemExit(f"A03 {mode} control failed (adb exit {run.returncode})")
        print(f"A03 {mode} control observed expected outcome")
    finally:
        failed = sys.exc_info()[0] is not None
        errors = cleanup(adb, fixtures, proxy, control)
        for error in errors:
            print(f"A03 cleanup failed: {error}", file=sys.stderr)
        if errors and not failed:
            raise SystemExit("A03 cleanup failed")


if __name__ == "__main__":
    main()
