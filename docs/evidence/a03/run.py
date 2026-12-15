#!/usr/bin/env python3
"""Run the A03 probe against two isolated A02 fixtures on a private emulator."""
import json
import os
from pathlib import Path
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[3]
PACKAGE = "jp.ydog.kelpi.a03"


def main():
    if len(sys.argv) != 3 or not sys.argv[1].startswith("emulator-"):
        raise SystemExit("Usage: ANDROID_ADB_SERVER_PORT=PORT run.py emulator-SERIAL /path/to/a03-probe-debug.apk")
    if not os.environ.get("ANDROID_ADB_SERVER_PORT"):
        raise SystemExit("Set ANDROID_ADB_SERVER_PORT to a private ADB server")
    serial, apk = sys.argv[1:]
    adb = ["adb", "-s", serial]
    fixtures = []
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
        # OpenSSH may penalize the fixture's readiness connection briefly.
        time.sleep(2)
        arguments = []
        for i, (_, record) in enumerate(fixtures, 1):
            for name, value in (("port", record["port"]), ("user", record["user"]),
                                ("hostKey", record["hostKey"]), ("command", record["command"]),
                                ("terminal", record["terminal"])):
                arguments.extend(["-e", f"{name}{i}", str(value)])
        run = subprocess.run(adb + ["shell", "am", "instrument", "-w", "-r"] + arguments +
                             [f"{PACKAGE}/.ProbeInstrumentation"], text=True, timeout=90, capture_output=True)
        output = run.stdout
        print(output, end="")
        print(run.stderr, end="", file=sys.stderr)
        if run.returncode or "result=A03_ORIGINAL_SESSIONS_PASS" not in output or "INSTRUMENTATION_CODE: -1" not in output:
            raise SystemExit(f"A03 probe failed (adb exit {run.returncode})")
    finally:
        subprocess.run(adb + ["shell", "input", "keyevent", "KEYCODE_WAKEUP"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        subprocess.run(adb + ["uninstall", PACKAGE], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for item in fixtures:
            process = item[0] if isinstance(item, tuple) else item
            process.terminate()
            try:
                process.wait(timeout=25)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


if __name__ == "__main__":
    main()
