#!/usr/bin/env python3
"""A gated, loopback-only OpenAI chat-completions fixture for Pi.

Example: python3 model.py --prompt 'unique prompt' --response 'unique reply' \
    --gate /tmp/release --receipts /tmp/receipts --port 0

The first stdout line is the base URL. Each POST to /v1/chat/completions
increments the persistent decimal receipt count before waiting for --gate to
exist. No HTTP response, including an error, is sent before the gate opens.
Remove a stale gate before starting the fixture. The receipt file is retained
across restarts; use a fresh path for each experiment.
"""

import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import socket
import tempfile
import threading
import time

MAX_BODY = 2 * 1024 * 1024


class Server(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, args):
        super().__init__(("127.0.0.1", args.port), Handler)
        self.args = args
        self.lock = threading.Lock()
        self.receipts = Path(args.receipts)
        if self.receipts.exists():
            count = self.receipts.read_text().strip()
            if not count.isascii() or not count.isdecimal():
                raise ValueError("receipt file must contain a nonnegative decimal integer")
        else:
            self.write_count(0)

    def write_count(self, count):
        # Replace atomically so observers never see a partially written count.
        fd, name = tempfile.mkstemp(dir=self.receipts.parent, prefix=".receipts-")
        try:
            with os.fdopen(fd, "w") as stream:
                stream.write(f"{count}\n")
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(name, self.receipts)
        finally:
            if os.path.exists(name):
                os.unlink(name)

    def record_receipt(self):
        with self.lock:
            self.write_count(int(self.receipts.read_text().strip()) + 1)


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(self.server.args.timeout)

    def log_message(self, *args):
        pass

    def wait_for_gate(self):
        deadline = time.monotonic() + self.server.args.timeout
        while not Path(self.server.args.gate).is_file():
            if time.monotonic() >= deadline:
                self.close_connection = True
                return False
            time.sleep(min(0.05, max(0, deadline - time.monotonic())))
        return True

    def send_error(self, *args, **kwargs):
        if self.wait_for_gate():
            super().send_error(*args, **kwargs)

    def do_POST(self):
        if self.path == "/v1/chat/completions":
            self.server.record_receipt()
        if not self.wait_for_gate():
            return
        try:
            self.respond()
        except (BrokenPipeError, ConnectionResetError, socket.timeout):
            self.close_connection = True

    def respond(self):
        if self.path != "/v1/chat/completions":
            self.send_error(404)
            return
        try:
            size = int(self.headers.get("Content-Length", ""))
            if not 0 < size <= MAX_BODY:
                raise ValueError
            request = json.loads(self.rfile.read(size))
            messages = request["messages"]
            if not isinstance(messages, list):
                raise ValueError
            # Pi may encode user content as text or as an array of text parts.
            def text(content):
                if isinstance(content, str):
                    return content
                if isinstance(content, list):
                    return "".join(part.get("text", "") for part in content
                                   if isinstance(part, dict) and part.get("type") == "text")
                return ""
            if not any(isinstance(m, dict) and m.get("role") == "user"
                       and text(m.get("content")) == self.server.args.prompt for m in messages):
                raise ValueError
        except (ValueError, TypeError, KeyError, json.JSONDecodeError):
            self.send_error(400, "Invalid fixture request")
            return
        model = request.get("model", "fixture")
        if request.get("stream", False):
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Cache-Control", "no-cache")
            self.end_headers()
            for delta, finish in (({"role": "assistant", "content": self.server.args.response}, None),
                                  ({}, "stop")):
                chunk = {"id": "fixture", "object": "chat.completion.chunk", "created": 1,
                         "model": model, "choices": [{"index": 0, "delta": delta, "finish_reason": finish}]}
                self.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
            self.wfile.write(b"data: [DONE]\n\n")
            self.wfile.flush()
        else:
            result = {"id": "fixture", "object": "chat.completion", "created": 1, "model": model,
                      "choices": [{"index": 0, "message": {"role": "assistant", "content": self.server.args.response},
                                   "finish_reason": "stop"}]}
            body = json.dumps(result).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prompt", required=True, help="exact unique user message to accept")
    parser.add_argument("--response", required=True, help="assistant response to return")
    parser.add_argument("--gate", required=True, help="create this file to release responses")
    parser.add_argument("--receipts", required=True, help="persistent decimal POST receipt counter")
    parser.add_argument("--port", type=int, default=0, help="loopback port (default: ephemeral)")
    parser.add_argument("--timeout", type=float, default=60, help="gate and socket timeout in seconds (1–300)")
    args = parser.parse_args()
    if not args.prompt or not args.response or not 1 <= args.timeout <= 300 or not 0 <= args.port <= 65535:
        parser.error("prompt and response must be nonempty, timeout 1–300, and port 0–65535")
    if Path(args.gate).resolve() == Path(args.receipts).resolve():
        parser.error("gate and receipt paths must differ")
    with Server(args) as server:
        print(f"http://127.0.0.1:{server.server_port}/v1", flush=True)
        try:
            server.serve_forever(poll_interval=0.2)
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
