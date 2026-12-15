#!/usr/bin/env python3
import hashlib
import json
import os
import pty
import re
import select
import shutil
import subprocess
import tempfile
import time

if not __debug__:
    raise SystemExit("Run without Python optimization so the probe assertions execute")

PI = "/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi"
CORE = shutil.which("herdr-core")
assert os.path.isfile(PI) and CORE, "Install the pinned Pi executable and put herdr-core on PATH"
with open(PI, "rb") as binary:
    assert hashlib.sha256(binary.read()).hexdigest() == "55b700996ae5b4c6bc4e6f24dfe85a02326198b49d9b3b69fec1231eaeb6e6a4", "Unexpected Pi executable"
assert subprocess.check_output([PI, "--version"], text=True).strip() == "1.10.0"
assert subprocess.check_output([CORE, "--version"], text=True).strip() == "hc 0.1.23"

with tempfile.TemporaryDirectory(prefix="kelpi-p01-") as root:
    env = {"PATH": os.environ["PATH"], "HOME": root, "XDG_RUNTIME_DIR": root,
           "XDG_CONFIG_HOME": root + "/config", "XDG_DATA_HOME": root + "/data",
           "XDG_STATE_HOME": root + "/state", "HC_SOCKET": root + "/core.sock",
           "TERM": "xterm-256color", "LANG": "C.UTF-8"}

    def hc(*args):
        return subprocess.check_output([CORE, *args], env=env, cwd=root, text=True, timeout=30)

    try:
        launch = json.loads(hc("run", "--bg", "--no-parent", "--name", "p01", "--cwd", root,
                               PI, "--offline", "--agent-dir", root + "/agent",
                               "--session", root + "/session.jsonl", "--no-extensions",
                               "--no-mcp", "--no-skills", "--no-prompt-templates",
                               "--no-context-files", "--no-approve", "--name", "kelpi-p01"))
        terminal = launch["address"]
        deadline = time.monotonic() + 15
        while True:
            first = json.loads(hc("get", terminal))
            pid = first["pid"]
            pi_is_ready = (
                (first.get("foreground") or {}).get("pid") == pid
                and (first.get("status") or {}).get("state") == "idle"
                and "kelpi-p01" in hc("read", terminal)
            )
            if pi_is_ready:
                break
            assert first["state"] == "live" and time.monotonic() < deadline, first
            time.sleep(0.1)
        start = open(f"/proc/{pid}/stat").read().rsplit(") ", 1)[1].split()[19]
        hc("send", terminal, "/session")
        deadline = time.monotonic() + 15
        screen = ""
        session = None
        while time.monotonic() < deadline:
            screen = hc("read", terminal)
            session = re.search(r"\bID:\s*([0-9a-f-]{36})", screen)
            if session and "Name: kelpi-p01" in screen:
                break
            time.sleep(0.1)
        assert session and "Name: kelpi-p01" in screen, screen
        session_id = session.group(1)

        master, slave = pty.openpty()
        observer = subprocess.Popen([CORE, "attach", "--observe", terminal], stdin=slave,
                                    stdout=slave, stderr=slave, env=env, cwd=root,
                                    start_new_session=True)
        os.close(slave)
        data = b""
        try:
            deadline = time.monotonic() + 15
            while time.monotonic() < deadline and session_id.encode() not in data:
                readable, _, _ = select.select([master], [], [], 0.5)
                if readable:
                    data += os.read(master, 65536)
                if observer.poll() is not None:
                    break
            assert session_id.encode() in data and b"Session Info" in data, data[-4000:]
            assert observer.poll() is None, "observer exited before comparison"
            second = json.loads(hc("get", terminal))
            after = open(f"/proc/{pid}/stat").read().rsplit(") ", 1)[1].split()[19]
            assert second["pid"] == pid and second["state"] == "live" and start == after
            print("versions: Pi 1.10.0; herdr-core hc 0.1.23")
            print(f"Core terminal: {terminal}; Pi PID: {pid}; Linux start ticks: {start}")
            print(f"Pi /session ID: {session_id}; name: kelpi-p01")
            print("PASS: independent --observe attach received the same Session Info and ID")
            print("PASS: original PID and start ticks unchanged while observer attached")
        finally:
            observer.terminate()
            observer.wait(timeout=5)
            os.close(master)
    finally:
        subprocess.run([CORE, "server", "stop"], env=env, cwd=root,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=20)
