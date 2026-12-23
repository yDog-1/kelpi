#!/usr/bin/env python3
"""Keep the R01 host check's private fixture alive for an operator run."""

import argparse
import ctypes
import json
import os
from pathlib import Path
import runpy
import shlex
import shutil
import signal
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Event, Lock
import time

check = runpy.run_path(str(Path(__file__).with_name("check-host.py")))
BaseFixture, host = check["Fixture"], check["host"]
REQUEST_LIMIT = 64 * 1024


def record(root, name, row):
    with (root / name).open("ab", buffering=0) as log:
        log.write(json.dumps(row).encode() + b"\n")


class Model(host.Model):
    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        with self.server.call_lock:
            self.server.calls += 1
            call = self.server.calls
        root = self.server.root
        record(root, "model-calls", {"call": call, "messages": request["messages"]})
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        for content in ("synthetic ", f"loopback response {call}", None):
            chunk = {"id": "synthetic", "object": "chat.completion.chunk", "created": 1,
                     "model": "p05-synthetic", "choices": [{"index": 0,
                     "delta": {"role": "assistant", "content": content} if content else {},
                     "finish_reason": None if content else "stop"}]}
            self.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
            self.wfile.flush()
            if content == "synthetic ":
                (root / f"fragment-{call}").touch()
                deadline = time.monotonic() + 20
                while not (root / f"release-{call}").exists():
                    if time.monotonic() >= deadline:
                        record(root, "model-timeouts", {"call": call})
                        return
                    time.sleep(0.05)
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()


class Fixture(BaseFixture):
    def script(self, name, source):
        if name == "dispatch":
            self.require_private_core()
            source = shlex.join(["exec", sys.executable, "-IB", str(Path(__file__).resolve()),
                                 "dispatch", str(self.root)])
            # Bypass BaseFixture.script's standalone dispatch, not its relay or startup.
            return host.LiveFixture.script(self, name, source)
        return super().script(name, source)

    def start_pi(self, name, configured):
        if configured:
            self.model.RequestHandlerClass = Model
            self.model.root = self.root
            self.model.call_lock = Lock()
        return super().start_pi(name, configured)


def require_private_root(root):
    if (root.parent != Path("/tmp") or not root.name.startswith("kelpi-r01-") or root.resolve() != root
            or root.stat().st_uid != os.getuid() or root.stat().st_mode & 0o077):
        raise SystemExit("Expected a private R01 run directory")


def bridge(root, process):
    assert process.stdin is not None and process.stdout is not None
    line = sys.stdin.buffer.readline(REQUEST_LIMIT + 1)
    request = None
    if len(line) <= REQUEST_LIMIT and line.endswith(b"\n"):
        try:
            request = json.loads(line)
        except ValueError:
            pass
        if isinstance(request, dict):
            record(root, "bridge-requests", request)
    with process.stdin as stream:
        stream.write(line)
    for answer in process.stdout:
        reply = json.loads(answer)
        if isinstance(request, dict) and request.get("op") == "prompt-v4" and reply.get("kind") == "accepted":
            try:
                (root / "drop-next-ack").unlink()
            except FileNotFoundError:
                pass
            else:
                record(root, "dropped-acks", {"request": request, "reply": reply})
                return 1
        sys.stdout.buffer.write(answer)
        sys.stdout.buffer.flush()
    return process.wait()


def dispatch(root):
    require_private_root(root)
    original = os.environ.get("SSH_ORIGINAL_COMMAND")
    core = original in (host.CORE_COMMAND, f"'{host.CORE_COMMAND}'", "hc connect", "'hc' 'connect'")
    pi = original in (host.PI_COMMAND, f"'{host.PI_COMMAND}'")
    args = [sys.executable, "-I", str(root / "kelpi-relay"), str(root / "relay.json")]
    if not (core or pi):
        os.execv(args[0], args)
    for sig in (signal.SIGHUP, signal.SIGTERM):
        signal.signal(sig, interrupt)
    row = {"pid": os.getpid(), "command": original, "sshConnection": os.environ.get("SSH_CONNECTION")}
    record(root, "connections", dict(row, event="open"))
    process = None
    try:
        if core:
            process = subprocess.Popen(args)
            return process.wait()
        process = subprocess.Popen(args, stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        return bridge(root, process)
    except (KeyboardInterrupt, BrokenPipeError):
        return 1
    finally:
        if process is not None:
            host.stop(process)
            for stream in (process.stdin, process.stdout):
                if stream is not None:
                    stream.close()
        record(root, "connections", dict(row, event="close"))


def interrupt(_sig, _frame):
    raise KeyboardInterrupt


def export_client(root):
    with TemporaryDirectory(dir=root) as work:
        copy = Path(work) / "client"
        shutil.copy2(root / "client", copy)
        host.run("ssh-keygen", "-pq", "-m", "PEM", "-P", "", "-N", "", "-f", copy,
                 stdout=subprocess.DEVNULL)
        host.run("openssl", "pkcs8", "-topk8", "-nocrypt", "-in", copy, "-out", root / "client.pkcs8.pem")


def publish(fixture):
    root = fixture.root
    export_client(root)
    address, pid, ticks = fixture.identity()
    (root / "core.json").write_text(json.dumps({
        "core": fixture.core, "corePid": fixture.core_pid, "coreSocket": str(fixture.validate_socket()),
        "structuredTerminal": address, "fallbackTerminal": fixture.fallback,
        "pid": pid, "startTicks": ticks, "sessionId": fixture.session_id,
    }) + "\n")
    fingerprint = host.run("ssh-keygen", "-l", "-E", "sha256", "-f", root / "host.pub",
                           stdout=subprocess.PIPE, text=True).stdout.split()[1]
    (root / "endpoint.json").write_text(json.dumps({
        "host": "127.0.0.1", "port": fixture.port, "user": fixture.user,
        "hostKey": f"ssh-rsa {fixture.host_key}", "fingerprint": fingerprint,
        "wrongHostKey": f"ssh-rsa {fixture.wrong_key}",
    }) + "\n")


def reap_owned_children():
    children = Path(f"/proc/self/task/{os.getpid()}/children")
    deadline = time.monotonic() + 8
    while True:
        try:
            if os.waitpid(-1, os.WNOHANG)[0] != 0:
                continue
        except ChildProcessError:
            return
        left = deadline - time.monotonic()
        if left <= 0:
            raise RuntimeError("Fixture descendants remained after cleanup")
        for pid in children.read_text().split():
            try:
                os.kill(int(pid), signal.SIGTERM if left > 4 else signal.SIGKILL)
            except ProcessLookupError:
                pass
        time.sleep(0.05)


def serve(seconds):
    # Adopt fixture descendants that outlive the SSH listener or Core, including idle SSH transports.
    libc = ctypes.CDLL(None, use_errno=True)
    if libc.prctl(36, 1, 0, 0, 0) != 0:  # Linux PR_SET_CHILD_SUBREAPER
        code = ctypes.get_errno()
        raise OSError(code, os.strerror(code))
    stop = Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, lambda *_: stop.set())
    with TemporaryDirectory(prefix="kelpi-r01-", dir="/tmp") as work:
        fixture = Fixture(Path(work).resolve())
        try:
            with fixture.start():
                publish(fixture)
                print(fixture.root, flush=True)
                stop.wait(seconds)
        finally:
            reap_owned_children()


def attach(root):
    require_private_root(root)
    meta = json.loads((root / "core.json").read_text())
    fixture = BaseFixture(root)
    fixture.core = meta["core"]
    fixture.core_pid = meta["corePid"]
    fixture.env = host.environment(root)
    fixture.env["HC_SOCKET"] = meta["coreSocket"]
    fixture.require_private_core()
    os.chdir(root)
    os.execve(fixture.core, [fixture.core, "attach", meta["structuredTerminal"]], fixture.env)


def main():
    if not __debug__:
        raise SystemExit("Run without Python optimization")
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    run = commands.add_parser("run", help="start a fresh private fixture")
    run.add_argument("--seconds", type=int, default=1800)
    for action in ("attach", "dispatch"):
        commands.add_parser(action).add_argument("root", type=Path)
    args = parser.parse_args()
    if args.command == "dispatch":
        return dispatch(args.root)
    if args.command == "attach":
        return attach(args.root)
    if not 1 <= args.seconds <= 7200:
        parser.error("--seconds must be between 1 and 7200")
    serve(args.seconds)


if __name__ == "__main__":
    sys.exit(main())
