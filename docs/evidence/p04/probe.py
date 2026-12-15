#!/usr/bin/env python3
import ctypes
import errno
import hashlib
import json
import os
from pathlib import Path
import re
import signal
import shutil
import socket
import subprocess
import struct
import tempfile
import time

if not __debug__:
    raise SystemExit("Run without Python optimization")
PI = "/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi"
CORE = shutil.which("herdr-core")
assert CORE
assert hashlib.sha256(Path(PI).read_bytes()).hexdigest() == "55b700996ae5b4c6bc4e6f24dfe85a02326198b49d9b3b69fec1231eaeb6e6a4"

if (os.uname().sysname, os.uname().machine) != ("Linux", "x86_64"):
    raise SystemExit("This probe requires Linux x86-64")


class Filter(ctypes.Structure):
    _fields_ = [("code", ctypes.c_ushort), ("jt", ctypes.c_ubyte), ("jf", ctypes.c_ubyte), ("k", ctypes.c_uint)]


class Program(ctypes.Structure):
    _fields_ = [("length", ctypes.c_ushort), ("filter", ctypes.POINTER(Filter))]


BPF_LOAD_WORD_ABS = 0x20
BPF_JUMP_EQUAL = 0x15
BPF_RETURN = 0x06
SECCOMP_SYSCALL_NUMBER_OFFSET = 0
SECCOMP_ARG0_OFFSET = 16
X86_64_SYS_SOCKET = 41
SECCOMP_RET_ERRNO = 0x00050000
SECCOMP_RET_ALLOW = 0x7FFF0000
PR_SET_NO_NEW_PRIVS = 38
PR_SET_SECCOMP = 22
SECCOMP_MODE_FILTER = 2
filters = (Filter * 6)(
    Filter(BPF_LOAD_WORD_ABS, 0, 0, SECCOMP_SYSCALL_NUMBER_OFFSET),
    Filter(BPF_JUMP_EQUAL, 0, 3, X86_64_SYS_SOCKET),
    Filter(BPF_LOAD_WORD_ABS, 0, 0, SECCOMP_ARG0_OFFSET),
    Filter(BPF_JUMP_EQUAL, 1, 0, socket.AF_UNIX),
    Filter(BPF_RETURN, 0, 0, SECCOMP_RET_ERRNO | errno.EPERM),
    Filter(BPF_RETURN, 0, 0, SECCOMP_RET_ALLOW),
)
program = Program(len(filters), filters)
libc = ctypes.CDLL(None, use_errno=True)
if libc.prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0:
    raise OSError(ctypes.get_errno(), "Could not set no-new-privileges")
if libc.prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, ctypes.byref(program)) != 0:
    raise OSError(ctypes.get_errno(), "Could not install the probe socket filter")
try:
    socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    raise AssertionError("network fence failed")
except PermissionError:
    pass
SAFE_ENV = {"PATH": "/usr/bin:/bin", "HOME": "/nonexistent", "LANG": "C.UTF-8"}
assert subprocess.check_output([PI, "--version"], env=SAFE_ENV, text=True).strip() == "1.10.0"
assert subprocess.check_output([CORE, "--version"], env=SAFE_ENV, text=True).strip() == "hc 0.1.23"
HERE = Path(__file__).resolve().parent


def wait_for(fn):
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        result = fn()
        if result:
            return result
        time.sleep(0.1)
    raise AssertionError("timed out waiting for fixture")


def records(path):
    return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []


def run_case(mode):
    with tempfile.TemporaryDirectory(prefix="p04-") as temp:
        root = Path(temp)
        extensions = root / "agent/extensions"
        extensions.mkdir(parents=True)
        shutil.copy(HERE / "sentinel.ts", extensions / "sentinel.ts")
        if mode == "startup":
            shutil.copy(HERE / "fixture.ts", extensions / "bridge.ts")
        (root / "agent/models.json").write_text(json.dumps({"providers": {"p04-local": {
            "baseUrl": "http://127.0.0.1:1/v1", "api": "openai-completions",
            "apiKey": "synthetic", "models": [{"id": "p04-synthetic"}]
        }}}))
        env = {"PATH": "/usr/bin:/bin", "HOME": temp, "P04_ROOT": temp,
               "XDG_RUNTIME_DIR": temp, "XDG_CONFIG_HOME": temp + "/config",
               "XDG_DATA_HOME": temp + "/data", "XDG_STATE_HOME": temp + "/state",
               "HC_SOCKET": temp + "/core.sock", "TERM": "xterm-256color", "LANG": "C.UTF-8"}

        def hc(*args):
            return subprocess.check_output([CORE, *args], env=env, cwd=temp, text=True, timeout=30)

        try:
            terminal = json.loads(hc("run", "--bg", "--no-parent", "--name", "p04", "--cwd", temp,
                                     PI, "--offline", "--provider", "p04-local", "--model", "p04-synthetic", "--agent-dir", str(root / "agent"),
                                     "--session", str(root / "session.jsonl"), "--no-mcp", "--no-skills",
                                     "--no-prompt-templates", "--no-context-files", "--no-approve",
                                     "--name", "kelpi-p04"))["address"]
            def ready():
                info = json.loads(hc("get", terminal))
                return info if info.get("foreground", {}).get("pid") == info["pid"] and (info.get("status") or {}).get("state") == "idle" and "kelpi-p04" in hc("read", terminal) else None
            try:
                info = wait_for(ready)
            except AssertionError:
                print(hc("get", terminal), hc("read", terminal))
                raise
            pid = info["pid"]
            assert "p04-synthetic" in hc("read", terminal), "synthetic model not displayed"
            ticks = Path(f"/proc/{pid}/stat").read_text().rsplit(") ", 1)[1].split()[19]
            hc("send", terminal, "/session")
            def session_screen():
                match = re.search(r"\bID:\s*([0-9a-f-]{36})", hc("read", terminal))
                return match.group(1) if match else None
            session = wait_for(session_screen)
            if mode == "reload":
                assert not (root / "bridge.sock").exists()
                shutil.copy(HERE / "fixture.ts", extensions / "bridge.ts")
                time.sleep(0.5)
                assert not (root / "bridge.sock").exists(), "installation unexpectedly loaded extension"
                hc("send", terminal, "/reload")
            wait_for(lambda: (root / "bridge.sock").exists())
            with socket.socket(socket.AF_UNIX) as client:
                client.settimeout(5)
                client.connect(str(root / "bridge.sock"))
                identity = json.loads(client.makefile().readline())
            assert identity == {"pid": pid, "session": session}, identity
            assert Path(f"/proc/{pid}/stat").read_text().rsplit(") ", 1)[1].split()[19] == ticks
            bridge = wait_for(lambda: records(root / "events.jsonl"))
            sentinel = records(root / "sentinel.jsonl")
            assert bridge == [{"type": "start", "reason": mode, "pid": pid, "session": session}]
            if mode == "reload":
                assert [(x["type"], x["reason"]) for x in sentinel] == [("start", "startup"), ("shutdown", "reload"), ("start", "reload")], sentinel
            else:
                assert [(x["type"], x["reason"]) for x in sentinel] == [("start", "startup")], sentinel
            hc("send", terminal, "/reload")
            wait_for(lambda: len(records(root / "events.jsonl")) >= 3)
            events = records(root / "events.jsonl")
            assert [(x["type"], x["reason"]) for x in events] == [("start", mode), ("shutdown", "reload"), ("start", "reload")], events
            with socket.socket(socket.AF_UNIX) as client:
                client.settimeout(5)
                client.connect(str(root / "bridge.sock"))
                assert json.loads(client.makefile().readline()) == identity
            assert Path(f"/proc/{pid}/stat").read_text().rsplit(") ", 1)[1].split()[19] == ticks
            os.kill(pid, signal.SIGTERM)
            wait_for(lambda: any(x["type"] == "shutdown" and x["reason"] == "quit" for x in records(root / "events.jsonl")))
            wait_for(lambda: not (root / "bridge.sock").exists())
            wait_for(lambda: not Path(f"/proc/{pid}").exists() or Path(f"/proc/{pid}/stat").read_text().rsplit(") ", 1)[1].split()[0] == "Z")
            print(f"{mode}: PID {pid}, start ticks {ticks}, session {session}; bridge identity matched /session")
            print(f"{mode}: bridge start={mode}, shutdown=reload, start=reload, shutdown=quit; socket rebound then removed")
            print(f"{mode}: initial sentinel=" + ", ".join(x["type"] + ":" + x["reason"] for x in sentinel))
        finally:
            core_pid = None
            if (root / "core.sock").exists():
                with socket.socket(socket.AF_UNIX) as client:
                    client.connect(str(root / "core.sock"))
                    core_pid = struct.unpack("3i", client.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))[0]
            subprocess.run([CORE, "server", "stop"], env=env, cwd=temp, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=20, check=True)
            if core_pid:
                wait_for(lambda: not Path(f"/proc/{core_pid}").exists() or Path(f"/proc/{core_pid}/stat").read_text().rsplit(") ", 1)[1].split()[0] == "Z")
                print("isolated Core server exited")


print("versions: Pi 1.10.0; herdr-core hc 0.1.23")
run_case("startup")
run_case("reload")
print("PASS: both local fixture paths")
