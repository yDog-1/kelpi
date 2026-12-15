#!/usr/bin/env python3
import ctypes
import errno
import fcntl
import hashlib
import json
import os
import pty
import select
import shutil
import socket
import struct
import subprocess
import tempfile
import termios
import time
from pathlib import Path

if not __debug__:
    raise SystemExit("Run without Python optimization")
PI = "/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi"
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

HERE = Path(__file__).resolve().parent
with tempfile.TemporaryDirectory(prefix="p06-") as temp:
    root = Path(temp)
    agent = root / "agent"
    (agent / "extensions").mkdir(parents=True)
    for name in ("fixture.ts", "observer.ts"):
        shutil.copy(HERE / name, agent / "extensions" / name)
    (agent / "models.json").write_text(json.dumps({"providers": {"p06-local": {
        "baseUrl": "http://127.0.0.1:1/v1", "api": "openai-completions", "apiKey": "synthetic",
        "models": [{"id": "p06-synthetic"}]}}}))
    env = {"PATH": "/usr/bin:/bin", "HOME": temp, "TERM": "xterm-256color", "LANG": "C.UTF-8",
           "XDG_RUNTIME_DIR": temp, "XDG_CONFIG_HOME": temp + "/config", "XDG_DATA_HOME": temp + "/data",
           "XDG_STATE_HOME": temp + "/state"}
    assert subprocess.check_output([PI, "--version"], env=env, text=True).strip() == "1.10.0"
    master, slave = pty.openpty()
    fcntl.ioctl(slave, termios.TIOCSWINSZ, struct.pack("HHHH", 40, 120, 0, 0))
    process = subprocess.Popen([PI, "--offline", "--provider", "p06-local", "--model", "p06-synthetic",
        "--agent-dir", str(agent), "--session", str(root / "session.jsonl"), "--no-mcp", "--no-skills",
        "--no-prompt-templates", "--no-context-files", "--no-approve", "--no-tools", "--name", "kelpi-p06"],
        cwd=temp, env=env, stdin=slave, stdout=slave, stderr=slave, start_new_session=True)
    os.close(slave)
    output = bytearray()

    def records(name):
        path = root / name
        return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []
    def wait(predicate, label):
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            if process.poll() is not None:
                raise RuntimeError(f"Pi exited {process.returncode}: {output[-3000:]!r}")
            ready, _, _ = select.select([master], [], [], 0.05)
            if ready:
                output.extend(os.read(master, 65536))
            if predicate():
                return
        raise TimeoutError(f"{label}: {output[-3000:]!r}, events={records('events.jsonl')}, results={records('results.jsonl')}")
    try:
        wait(lambda: b"p06-synthetic" in output and b"kelpi-p06" in output and (root / "ready").exists(), "Pi ready")
        pid = process.pid
        identity = json.loads((root / "ready").read_text())
        assert identity["pid"] == pid and identity["session"]
        ticks = Path(f"/proc/{pid}/stat").read_text().rsplit(") ", 1)[1].split()[19]
        cases = [("select", b"\r", "Alpha"), ("select", b"\x1b", None),
                 ("input", b"hello p06\r", "hello p06"), ("input", b"\x1b", None),
                 ("confirm", b"\r", True), ("confirm", b"\x1b", False)]
        for index, (kind, keys, expected) in enumerate(cases):
            output.clear()
            os.write(master, f"/p06 {kind}\r".encode())
            wait(lambda: len(records("events.jsonl")) >= index * 2 + 1 and f"P06 {kind}".encode() in output, "dialog start")
            start = records("events.jsonl")[index * 2]
            assert start == {"pid": pid, "event": {"type": "ui_prompt_start", "reason": "ui_prompt", "kind": kind, "title": f"P06 {kind}"}}, start
            os.write(master, keys)
            wait(lambda: len(records("results.jsonl")) == index + 1 and len(records("events.jsonl")) >= index * 2 + 2, "dialog outcome")
            end = records("events.jsonl")[index * 2 + 1]
            assert end == {"pid": pid, "event": {"type": "ui_prompt_end", "reason": "ui_prompt", "kind": kind, "title": f"P06 {kind}"}}, end
            result = records("results.jsonl")[-1]
            assert result == {"kind": kind, "result": expected, "pid": pid}, result
            assert Path(f"/proc/{pid}/stat").read_text().rsplit(") ", 1)[1].split()[19] == ticks
            print(f"{kind}: terminal {'cancel' if index % 2 else 'answer'} -> {expected!r}, callback count={index + 1}", flush=True)
        events = records("events.jsonl")
        print("observed events:", json.dumps(events, sort_keys=True), flush=True)
        assert len(events) == 12 and all(x["pid"] == pid for x in events)
        assert len(records("results.jsonl")) == len(cases)
        print(f"PASS same Pi PID {pid}, start ticks {ticks}; session {identity['session']}; six callbacks, twelve events; no model prompts", flush=True)
    finally:
        if process.poll() is None:
            process.terminate()
            try: process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)
        os.close(master)
