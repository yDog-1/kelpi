#!/usr/bin/env python3
import hashlib
import json
import os
import re
import select
import shutil
import subprocess
import tempfile
import time

if not __debug__:
    raise SystemExit("Run without Python optimization")
pi = "/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi"
core = shutil.which("herdr-core")
assert os.path.isfile(pi) and core
with open(pi, "rb") as binary:
    assert hashlib.sha256(binary.read()).hexdigest() == "55b700996ae5b4c6bc4e6f24dfe85a02326198b49d9b3b69fec1231eaeb6e6a4", "Unexpected Pi executable"
assert subprocess.check_output([pi, "--version"], text=True).strip() == "1.10.0"
assert subprocess.check_output([core, "--version"], text=True).strip() == "hc 0.1.23"

with tempfile.TemporaryDirectory(prefix="kelpi-p03-") as root:
    env = {"PATH": os.environ["PATH"], "HOME": root, "XDG_RUNTIME_DIR": root,
           "XDG_CONFIG_HOME": root + "/config", "XDG_DATA_HOME": root + "/data",
           "XDG_STATE_HOME": root + "/state", "HC_SOCKET": root + "/core.sock",
           "TERM": "xterm-256color", "LANG": "C.UTF-8"}
    flags = ["--offline", "--agent-dir", root + "/agent", "--no-extensions",
             "--no-mcp", "--no-skills", "--no-prompt-templates", "--no-context-files",
             "--no-approve"]

    def hc(*args):
        return subprocess.check_output([core, *args], env=env, cwd=root, text=True, timeout=30)

    def wait_screen(address, predicate):
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            screen = hc("read", address)
            if predicate(screen):
                return screen
            time.sleep(0.1)
        raise AssertionError(screen[-3000:])

    def ticks(pid):
        with open(f"/proc/{pid}/stat") as f:
            return f.read().rsplit(") ", 1)[1].split()[19]

    rpc = None
    try:
        launch = json.loads(hc("run", "--bg", "--no-parent", "--name", "p03", "--cwd", root,
                               pi, *flags, "--session", root + "/session.jsonl", "--name", "kelpi-p03"))
        address = launch["address"]
        deadline = time.monotonic() + 15
        while True:
            info = json.loads(hc("get", address))
            pid = info["pid"]
            if ((info.get("foreground") or {}).get("pid") == pid
                    and (info.get("status") or {}).get("state") == "idle"
                    and "kelpi-p03" in hc("read", address)):
                break
            assert info["state"] == "live" and time.monotonic() < deadline
            time.sleep(0.1)
        start = ticks(pid)
        hc("send", address, "/session")
        screen = wait_screen(address, lambda s: re.search(r"\bID:\s*[0-9a-f-]{36}", s) is not None)
        session_id = re.search(r"\bID:\s*([0-9a-f-]{36})", screen).group(1)
        hc("send", address, '{"id":"p03-native","type":"get_state"}')
        screen = wait_screen(address, lambda s: "Error: No API key found" in s)
        assert not re.search(r'"type"\s*:\s*"response"', screen), screen
        assert json.loads(hc("get", address))["pid"] == pid and ticks(pid) == start
        print("interactive: /session confirmed; RPC get_state submitted as terminal text, no JSON response")
        print(f"interactive identity: pid={pid} start_ticks={start} session={session_id}")

        rpc = subprocess.Popen([pi, *flags, "--mode", "rpc", "--no-session"], cwd=root, env=env,
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        assert rpc.pid != pid
        commands = [dict(id="state", type="get_state"),
                    dict(id="local", type="bash", command="printf 'kelpi-p03-event\\n'")]
        for command in commands:
            rpc.stdin.write((json.dumps(command) + "\n").encode())
        rpc.stdin.flush()
        records = []
        buffer = b""
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            ready, _, _ = select.select([rpc.stdout], [], [], 0.5)
            if ready:
                chunk = os.read(rpc.stdout.fileno(), 65536)
                if not chunk:
                    break
                buffer += chunk
                while b"\n" in buffer:
                    line, buffer = buffer.split(b"\n", 1)
                    records.append(json.loads(line))
            if (any(r.get("id") == "state" and r.get("success") is True for r in records)
                    and any(r.get("id") == "local" and r.get("success") is True for r in records)
                    and any(r.get("type") == "bash_execution_update" and "kelpi-p03-event" in str(r)
                            for r in records)):
                break
        else:
            raise AssertionError(records)
        assert any(r.get("id") == "local" and r.get("success") is True for r in records), records
        assert any(r.get("type") == "bash_execution_update" and "kelpi-p03-event" in str(r) for r in records), records
        assert any(r.get("id") == "state" and r.get("success") is True for r in records), records
        assert json.loads(hc("get", address))["pid"] == pid and ticks(pid) == start
        print(f"fresh RPC: pid={rpc.pid}; get_state and bash accepted; bash_execution_update received")
        print("PASS: original interactive PID and start ticks unchanged")
    finally:
        if rpc is not None:
            if rpc.stdin:
                rpc.stdin.close()
            try:
                rpc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                rpc.kill()
                rpc.wait(timeout=5)
        subprocess.run([core, "server", "stop"], env=env, cwd=root,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=20)
