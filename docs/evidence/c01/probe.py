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

from mapping import map_event

CORE = shutil.which("herdr-core")
assert CORE and subprocess.check_output([CORE, "--version"], text=True).strip() == "hc 0.1.23"
HERE = Path(__file__).resolve().parent
with tempfile.TemporaryDirectory(prefix="kelpi-c01-") as temp:
    root = Path(temp)
    agent = root / "agent"
    (agent / "extensions").mkdir(parents=True)
    for name in ("fixture.ts", "observer.ts"):
        shutil.copy(HERE / name, agent / "extensions" / name)
    (agent / "models.json").write_text(json.dumps({"providers": {"p06-local": {
        "baseUrl": "http://127.0.0.1:1/v1", "api": "openai-completions", "apiKey": "synthetic",
        "models": [{"id": "p06-synthetic"}]}}}))
    env = {"PATH": os.environ["PATH"], "HOME": temp, "TERM": "xterm-256color", "LANG": "C.UTF-8",
           "XDG_RUNTIME_DIR": temp, "XDG_CONFIG_HOME": temp + "/config", "XDG_DATA_HOME": temp + "/data",
           "XDG_STATE_HOME": temp + "/state", "HC_SOCKET": temp + "/core.sock"}
    assert subprocess.check_output([PI, "--version"], env=env, text=True).strip() == "1.10.0"

    def hc(*args):
        return subprocess.check_output([CORE, *args], cwd=temp, env=env, text=True, timeout=30)

    def records(name):
        path = root / name
        return [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []

    def wait(predicate, label):
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            if predicate():
                return
            time.sleep(0.05)
        raise TimeoutError(f"{label}: events={records('events.jsonl')}, results={records('results.jsonl')}")

    observer = None
    master = None
    try:
        launch = json.loads(hc("run", "--bg", "--no-parent", "--name", "c01", "--cwd", temp,
            PI, "--offline", "--provider", "p06-local", "--model", "p06-synthetic",
            "--agent-dir", str(agent), "--session", str(root / "session.jsonl"), "--no-mcp", "--no-skills",
            "--no-prompt-templates", "--no-context-files", "--no-approve", "--no-tools", "--name", "kelpi-c01"))
        terminal = launch["address"]
        pid = json.loads(hc("get", terminal))["pid"]
        wait(lambda: (root / "ready").exists() and "kelpi-c01" in hc("read", terminal), "Pi ready")
        identity = json.loads((root / "ready").read_text())
        assert identity["pid"] == pid and identity["session"]
        ticks = Path(f"/proc/{pid}/stat").read_text().rsplit(") ", 1)[1].split()[19]
        hc("send", terminal, "/session")
        wait(lambda: identity["session"] in hc("read", terminal), "session info")
        master, slave = pty.openpty()
        fcntl.ioctl(slave, termios.TIOCSWINSZ, struct.pack("HHHH", 40, 120, 0, 0))
        observer = subprocess.Popen([CORE, "attach", "--observe", terminal], stdin=slave, stdout=slave,
                                    stderr=slave, env=env, cwd=temp, start_new_session=True)
        os.close(slave)
        observed = bytearray()
        def observer_has_session():
            ready, _, _ = select.select([master], [], [], 0.05)
            if ready:
                observed.extend(os.read(master, 65536))
            return identity["session"].encode() in observed and b"Session Info" in observed
        wait(observer_has_session, "independent observer session")
        assert observer.poll() is None
        cases = [("select", "enter", "Alpha"), ("select", "esc", None),
                 ("input", "answer", "hello p06"), ("input", "esc", None),
                 ("confirm", "enter", True), ("confirm", "esc", False)]
        for index, (kind, key, expected) in enumerate(cases):
            hc("send", terminal, f"/p06 {kind}")
            wait(lambda: len(records("events.jsonl")) >= index * 2 + 1 and f"P06 {kind}" in hc("read", terminal), "dialog start")
            start = records("events.jsonl")[index * 2]
            assert start == {"pid": pid, "event": {"type": "ui_prompt_start", "reason": "ui_prompt", "kind": kind, "title": f"P06 {kind}"}}, start
            assert map_event(start["event"]) == {"state": "open", "kind": kind, "title": f"P06 {kind}"}
            if key == "answer":
                hc("send", "--force", terminal, "hello p06")
            else:
                hc("keys", terminal, key)
            wait(lambda: len(records("results.jsonl")) == index + 1 and len(records("events.jsonl")) >= index * 2 + 2, "dialog end")
            end = records("events.jsonl")[index * 2 + 1]
            assert end == {"pid": pid, "event": {"type": "ui_prompt_end", "reason": "ui_prompt", "kind": kind, "title": f"P06 {kind}"}}, end
            assert map_event(end["event"]) == {"state": "closed"}
            assert records("results.jsonl")[-1] == {"kind": kind, "result": expected, "pid": pid}
            assert observer.poll() is None
            assert json.loads(hc("get", terminal))["pid"] == pid
            assert Path(f"/proc/{pid}/stat").read_text().rsplit(") ", 1)[1].split()[19] == ticks
            print(f"{kind} {key}: callback {expected!r}; mapped open then closed", flush=True)
        events = records("events.jsonl")
        assert len(events) == 12 and len(records("results.jsonl")) == 6
        for i in (0, 4, 8):
            assert events[i]["event"] == events[i + 2]["event"]
            assert events[i + 1]["event"] == events[i + 3]["event"]
        print(f"PASS observer saw session {identity['session']}; original PID {pid}, start ticks {ticks}; answer/cancel events identical", flush=True)
    finally:
        try:
            if observer is not None:
                observer.terminate()
                try:
                    observer.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    observer.kill()
                    observer.wait(timeout=5)
            if master is not None:
                os.close(master)
        finally:
            subprocess.run([CORE, "server", "stop"], env=env, cwd=temp,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=20, check=True)
