#!/usr/bin/env python3
"""Linux only: run against Pi 1.10.0 with a temporary home and loopback model."""
import argparse
import base64
import errno
import fcntl
import json
import os
from pathlib import Path
import pty
import select
import shutil
import signal
import socket
import struct
import subprocess
import tempfile
import termios
import threading
import time
from http.server import BaseHTTPRequestHandler, HTTPServer

# Synthetic 1x1 PNG; never read an operator-supplied image.
PIXEL = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"


PROBE_TIMEOUT = 10
EXIT_GRACE = 1
SERVER_JOIN_TIMEOUT = 2


class LoopbackServer(HTTPServer):
    timeout = 0.1

    def __init__(self, address, handler):
        super().__init__(address, handler)
        self.stopping = threading.Event()
        self.connection = None

    def get_request(self):
        connection, address = super().get_request()
        connection.settimeout(1)
        self.connection = connection
        if self.stopping.is_set():
            connection.close()
            raise OSError("Loopback server is stopping")
        return connection, address

    def serve(self):
        while not self.stopping.is_set():
            self.handle_request()

    def stop(self):
        self.stopping.set()
        if self.connection is not None:
            try:
                self.connection.shutdown(socket.SHUT_RDWR)
            except OSError as error:
                if error.errno not in (errno.EBADF, errno.ENOTCONN):
                    raise


def read_until(master, marker):
    deadline = time.monotonic() + PROBE_TIMEOUT
    output = bytearray()
    while marker not in output:
        remaining = deadline - time.monotonic()
        if remaining <= 0 or not select.select([master], [], [], remaining)[0]:
            raise AssertionError(f"Missing {marker!r} in fixture output: {output[-4000:]!r}")
        try:
            chunk = os.read(master, 8192)
        except OSError as error:
            if error.errno != errno.EIO:  # Linux PTY after the slave closes.
                raise
            chunk = b""
        if not chunk:
            raise AssertionError(f"Fixture exited before {marker!r}: {output[-4000:]!r}")
        output.extend(chunk)


def signal_fixture(pid, sig):
    try:
        os.killpg(pid, sig)
    except ProcessLookupError:
        # The PTY child may not have started its own session yet.
        try:
            os.kill(pid, sig)
        except ProcessLookupError:
            pass


def fixture_exited(pid):
    deadline = time.monotonic() + EXIT_GRACE
    while os.waitid(os.P_PID, pid, os.WEXITED | os.WNOHANG | os.WNOWAIT) is None:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            return False
        time.sleep(min(0.02, remaining))
    return True


def stop_fixture(pid):
    signal_fixture(pid, signal.SIGTERM)
    fixture_exited(pid)
    signal_fixture(pid, signal.SIGKILL)
    if not fixture_exited(pid):
        raise TimeoutError("Fixture did not exit after SIGKILL")
    # Catch a group created between killpg and its PID-only fallback. The unreaped leader pins the ID.
    signal_fixture(pid, signal.SIGKILL)
    os.waitpid(pid, os.WNOHANG)


def probe(pi, root):
    requests = []

    class Model(BaseHTTPRequestHandler):
        def do_POST(self):
            assert self.path == "/v1/chat/completions"
            length = int(self.headers["Content-Length"])
            body = self.rfile.read(length)
            if len(body) != length:
                return  # The probe closed an incomplete request during teardown.
            requests.append(json.loads(body))
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.end_headers()
            for delta, finish in [({"role": "assistant", "content": "Synthetic reply"}, None), ({}, "stop")]:
                chunk = {"id": "fixture", "object": "chat.completion.chunk", "created": 1, "model": "fixture",
                         "choices": [{"index": 0, "delta": delta, "finish_reason": finish}]}
                self.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
            self.wfile.write(b"data: [DONE]\n\n")

        def log_message(self, *_args):
            pass

    env = {"HOME": str(root), "PI_CODING_AGENT_DIR": str(root), "TERM": "xterm-256color",
           "PATH": os.environ.get("PATH", os.defpath), "LANG": "C.UTF-8"}
    version = subprocess.check_output([pi, "--version"], cwd=root, env=env, text=True, timeout=PROBE_TIMEOUT)
    assert version.strip() == "1.10.0"
    (root / "pixel.png").write_bytes(base64.b64decode(PIXEL))
    # Copy away from the checkout so Pi discovers no project configuration.
    fixture = root / "image-input.ts"
    shutil.copyfile(Path(__file__).with_name(fixture.name), fixture)
    with LoopbackServer(("127.0.0.1", 0), Model) as model:
        worker = threading.Thread(target=model.serve, daemon=True)
        (root / "models.json").write_text(json.dumps({"providers": {"loopback": {
            "baseUrl": f"http://127.0.0.1:{model.server_port}/v1", "api": "openai-completions",
            "apiKey": "synthetic", "models": [{"id": "fixture", "input": ["text", "image"]}],
        }}}))
        pid, master = pty.fork()
        if pid == 0:
            try:
                os.chdir(root)
                os.execve(pi, [pi, "--offline", "--no-session", "--no-extensions", "--no-tools",
                               "--provider", "loopback", "--model", "fixture", "-e", str(fixture)], env)
            finally:
                os._exit(127)
        try:
            worker.start()
            fcntl.ioctl(master, termios.TIOCSWINSZ, struct.pack("HHHH", 30, 100, 0, 0))
            read_until(master, b"IMAGE_PROBE_READY")
            assert requests == []
            os.write(master, b"\x1bi")  # Alt+i, with neither CR nor LF.
            read_until(master, b"IMAGE_PROBE_SETTLED")
            assert len(requests) == 1, len(requests)
            user_messages = [message["content"] for message in requests[0]["messages"] if message["role"] == "user"]
            assert len(user_messages) == 1
            texts = [part["text"] for part in user_messages[0] if part["type"] == "text"]
            assert texts == ["Synthetic image probe"], texts
            assert [part["image_url"]["url"] for part in user_messages[0] if part["type"] == "image_url"] == [
                "data:image/png;base64," + PIXEL,
            ]
        finally:
            try:
                try:
                    stop_fixture(pid)
                finally:
                    os.close(master)
            finally:
                try:
                    model.stop()
                finally:
                    if worker.ident is not None:
                        worker.join(SERVER_JOIN_TIMEOUT)
                        if worker.is_alive():
                            raise TimeoutError("The loopback worker did not stop")
    print("PASS: zero requests before the shortcut; one request with exact caption and PNG, without Return")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pi", help="path to the Pi 1.10.0 executable")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="kelpi-176-") as directory:
        probe(os.path.abspath(args.pi), Path(directory))
