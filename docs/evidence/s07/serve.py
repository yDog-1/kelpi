#!/usr/bin/env python3

import json
import os
from pathlib import Path
import shlex
import signal
import socket
import sys
from tempfile import TemporaryDirectory
import threading
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "s05"))
import host


class Model(host.Model):
    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        with self.server.call_lock:
            self.server.calls += 1
            call = self.server.calls
        host.record(self.server.root, "model-calls", {"call": call, "messages": request["messages"]})
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        for part in ("synthetic ", f"loopback response {call}"):
            chunk = {"id": "synthetic", "object": "chat.completion.chunk", "created": 1,
                     "model": "p05-synthetic", "choices": [{"index": 0,
                     "delta": {"role": "assistant", "content": part}, "finish_reason": None}]}
            self.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
            self.wfile.flush()
            if part == "synthetic ":
                (self.server.root / f"fragment-{call}").touch()
                deadline = time.monotonic() + 300
                while not (self.server.root / f"release-{call}").exists():
                    if time.monotonic() > deadline:
                        return
                    time.sleep(0.1)
        chunk["choices"][0].update(delta={}, finish_reason="stop")
        self.wfile.write(f"data: {json.dumps(chunk)}\n\ndata: [DONE]\n\n".encode())
        self.wfile.flush()


class Fixture(host.LiveFixture):
    def script(self, name, source):
        if name == "dispatch":
            source = shlex.join(["exec", sys.executable, "-B", str(Path(__file__).resolve()),
                                  str(self.root), self.core])
        return super().script(name, source)

    def start_pi(self, name, configured):
        self.model.root = self.root
        self.model.call_lock = threading.Lock()
        return super().start_pi(name, configured)


def dispatch(root, core):
    signal.signal(signal.SIGTERM, stop)
    commands = {f"'{word}'": word for word in (host.CORE_COMMAND, host.PI_COMMAND)}
    command = commands.get(os.environ.get("SSH_ORIGINAL_COMMAND"))
    if command is None:
        raise SystemExit("Unsupported fixture command")
    connection = os.getpid()
    host.record(root, "connections", {"pid": connection, "command": command, "event": "open"})
    host.record(root, "ssh-commands", command)
    try:
        if command == host.CORE_COMMAND:
            host.relay(root, core)
            return
        line = sys.stdin.buffer.readline(65_537)
        if len(line) > 65_536 or not line.endswith(b"\n"):
            raise SystemExit("Expected one bounded bridge request")
        request = json.loads(line)
        host.record(root, "bridge-requests", request)
        for answer in host.read_bridge(root, line):
            reply = json.loads(answer)
            marker = root / "drop-next-ack"
            if request.get("op") == "prompt-v4" and reply.get("kind") == "accepted":
                try:
                    marker.unlink()
                except FileNotFoundError:
                    pass
                else:
                    host.record(root, "dropped-acks", {"request": request, "reply": reply})
                    return
            hold_status = (request.get("op") == "status" and reply.get("kind") == "settled"
                           and (root / "hold-status").exists())
            if hold_status:
                (root / "status-held").touch()
                host.wait_for(lambda: (root / "release-status").exists(), "tester releases settlement", seconds=24)
            sys.stdout.buffer.write(answer)
            sys.stdout.buffer.flush()
            if hold_status:
                (root / "status-sent").touch()
    finally:
        host.record(root, "connections", {"pid": connection, "command": command, "event": "close"})


def stop(_signal, _frame):
    raise KeyboardInterrupt


def main():
    signal.signal(signal.SIGTERM, stop)
    host.Model = Model
    try:
        with TemporaryDirectory(prefix="kelpi-s07-host-") as work:
            root = Path(work)
            fixture = Fixture(root)
            with fixture.start("complete"):
                address, pid, ticks = fixture.identity()
                print(json.dumps({"root": work, "port": fixture.port, "user": fixture.user,
                                  "clientKey": str(root / "client"), "hostKey": fixture.host_key,
                                  "wrongKey": fixture.wrong_key, "structuredTerminal": address,
                                  "fallbackTerminal": fixture.fallback, "pid": pid, "startTicks": ticks,
                                  "sessionId": fixture.session_id, "core": fixture.core,
                                  "coreSocket": fixture.env["HC_SOCKET"]}), flush=True)
                signal.pause()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    if len(sys.argv) == 3:
        dispatch(Path(sys.argv[1]), sys.argv[2])
    else:
        main()
