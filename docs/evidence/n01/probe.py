import contextlib
import hashlib
import json
import os
import pathlib
import selectors
import shutil
import subprocess
import tempfile
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread

if not __debug__:
    raise SystemExit("Run without Python optimization")

CORE = shutil.which("herdr-core")
PI = "/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi"
if not CORE or not os.path.isfile(PI):
    raise SystemExit("Pinned Pi executable and herdr-core are required")
with open(PI, "rb") as binary:
    assert hashlib.sha256(binary.read()).hexdigest() == "55b700996ae5b4c6bc4e6f24dfe85a02326198b49d9b3b69fec1231eaeb6e6a4", "Unexpected Pi executable"


def wait_for(condition, description):
    deadline = time.monotonic() + 8
    while time.monotonic() < deadline:
        value = condition()
        if value:
            return value
        time.sleep(0.04)
    raise TimeoutError(description)


def receive(process, deadline):
    data = bytearray()
    with selectors.DefaultSelector() as selector:
        selector.register(process.stdout, selectors.EVENT_READ)
        while not data.endswith(b"\n"):
            if not selector.select(max(0, deadline - time.monotonic())):
                raise TimeoutError("waiting for Core event")
            chunk = os.read(process.stdout.fileno(), 1)
            if not chunk:
                raise EOFError("Core connection closed")
            data.extend(chunk)
    return json.loads(data)


def rpc(process, method, params):
    request = {"jsonrpc": "2.0", "id": 1, "method": method, "params": params}
    process.stdin.write(json.dumps(request).encode() + b"\n")
    response = receive(process, time.monotonic() + 8)
    assert "result" in response, response
    return response["result"]


def next_event(process, event_type, state=None):
    deadline = time.monotonic() + 8
    while True:
        message = receive(process, deadline)
        if message.get("method") != "event":
            continue
        event = message["params"]
        if event["type"] != event_type:
            continue
        if state is None or (event["data"].get("status") or {}).get("state") == state:
            return event


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if "synthetic-error" in json.dumps(request["messages"][-1]["content"]):
            self.send_response(400)
            self.end_headers()
            self.wfile.write(b'{"error":{"message":"fixture interruption"}}')
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        for delta, stop in [({"role": "assistant", "content": "fixture completed"}, None), ({}, "stop")]:
            message = {"id": "p1", "object": "chat.completion.chunk", "created": 1,
                       "model": "fixture", "choices": [{"index": 0, "delta": delta, "finish_reason": stop}]}
            self.wfile.write(f"data: {json.dumps(message)}\n\n".encode())
        self.wfile.write(b"data: [DONE]\n\n")

    def log_message(self, *args):
        pass


def main():
    with tempfile.TemporaryDirectory(prefix="kelpi-evidence-") as temp:
        root = pathlib.Path(temp)
        for name in ("run", "state", "config", "agent", "sessions"):
            (root / name).mkdir()
        env = dict(PATH=os.environ["PATH"], HOME=temp, SHELL="/bin/sh", TERM="xterm-256color",
                   HC_SOCKET=str(root / "core.sock"), HC_SESSION=root.name, HC_SETTLE_MS="0",
                   XDG_RUNTIME_DIR=str(root / "run"), XDG_STATE_HOME=str(root / "state"),
                   XDG_CONFIG_HOME=str(root / "config"))

        assert subprocess.check_output([PI, "--version"], cwd=temp, env=env, text=True, timeout=8).strip() == "1.10.0"
        assert subprocess.check_output([CORE, "--version"], cwd=temp, env=env, text=True, timeout=8).strip() == "hc 0.1.23"

        def hc(*args):
            return subprocess.check_output([CORE, *args], cwd=temp, env=env, timeout=8)

        def record(terminal):
            return json.loads(hc("get", terminal, "--json"))

        def terminal(*args):
            return json.loads(hc("run", "--bg", "--no-parent", "--json", *args))["address"]

        @contextlib.contextmanager
        def connect():
            process = subprocess.Popen([CORE, "connect"], cwd=temp, env=env, stdin=subprocess.PIPE,
                                       stdout=subprocess.PIPE, bufsize=0)
            try:
                yield process
            finally:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=5)
                process.stdin.close()
                process.stdout.close()

        server = ThreadingHTTPServer(("127.0.0.1", 0), Model)
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            addon = root / "dialog.ts"
            addon.write_text('''export default function(pi) {
  pi.registerCommand("probe-confirm", {handler: async (_args, ctx) => {
    await ctx.ui.confirm("Synthetic confirmation", "Confirm fixture");
  }});
}''')
            models = {"providers": {"stub": {"baseUrl": f"http://127.0.0.1:{server.server_port}/v1",
                      "api": "openai-completions", "apiKey": "fixture", "models": [{"id": "fixture"}]}}}
            (root / "agent" / "models.json").write_text(json.dumps(models))
            (root / "agent" / "settings.json").write_text('{"retry":{"enabled":false}}')
            pi_terminal = terminal(PI, "--offline", "--agent-dir", str(root / "agent"),
                                   "--session", str(root / "sessions" / "fixture.jsonl"),
                                   "--no-extensions", "--no-mcp", "--no-skills", "--no-prompt-templates",
                                   "--no-context-files", "--no-approve", "-e", str(addon),
                                   "--provider", "stub", "--model", "fixture")

            def pi_is_idle():
                status = record(pi_terminal).get("status") or {}
                return status if status.get("state") == "idle" else None

            assert wait_for(pi_is_idle, "Pi idle")["app"] == "pi"
            with connect() as events:
                rpc(events, "events.subscribe", {"terminal": pi_terminal})
                hc("send", pi_terminal, "/probe-confirm")
                blocked = next_event(events, "status", "blocked")["data"]["status"]
                assert blocked["app"] == "pi" and blocked["kind"] == "permission"
                assert blocked["msg"] == "Synthetic confirmation"
                hc("keys", pi_terminal, "esc")
                next_event(events, "status", "idle")
                hc("send", pi_terminal, "synthetic-success")
                next_event(events, "status", "working")
                done = next_event(events, "status", "done")["data"]["status"]
                assert done["app"] == "pi"
                hc("send", pi_terminal, "synthetic-error")
                next_event(events, "status", "working")
                error = next_event(events, "status", "error")["data"]["status"]
                assert "fixture interruption" in error.get("msg", "")
                hc("keys", pi_terminal, "ctrl+d")
                finished = next_event(events, "finished")
                assert finished["data"]["exit_code"] == 0, finished
                print("Pi: idle → blocked → idle; working → done; working → error; live finished exit 0", flush=True)

            sender = root / "sender.py"
            sender.write_text('''import os
import pathlib
import time
root = pathlib.Path(__file__).parent
for gate, data in [("first", b"\\x1b]7501;state=blocked\\x1b\\\\"),
                   ("gap", b"\\x1b]7501;state=error\\x1b\\\\\\x1b]7501;state=done\\x1b\\\\"),
                   ("last", b"")]:
    while not (root / gate).exists():
        time.sleep(0.02)
    if data:
        os.write(1, data)
''')
            synthetic = terminal(shutil.which("python3"), str(sender))
            with connect() as witness:
                rpc(witness, "events.subscribe", {"terminal": synthetic})
                with connect() as subscriber:
                    rpc(subscriber, "events.subscribe", {"terminal": synthetic})
                    (root / "first").touch()
                    blocked = next_event(subscriber, "status", "blocked")
                (root / "gap").touch()
                missed_error = next_event(witness, "status", "error")
                missed_done = next_event(witness, "status", "done")
                assert blocked["seq"] < missed_error["seq"] < missed_done["seq"]
                with connect() as subscriber:
                    snapshot = rpc(subscriber, "events.subscribe", {"terminal": synthetic})
                    assert snapshot["seq"] >= missed_done["seq"], snapshot
                    assert snapshot["terminals"][0]["status"]["state"] == "done", snapshot
                    (root / "last").touch()
                    seen = []
                    deadline = time.monotonic() + 8
                    while True:
                        message = receive(subscriber, deadline)
                        if message.get("method") != "event":
                            continue
                        event = message["params"]
                        seen.append(event)
                        if event["type"] == "finished":
                            break
                    assert all(event["seq"] > snapshot["seq"] for event in seen), seen
                    assert not any(event["type"] == "status" and
                                   (event["data"].get("status") or {}).get("state") == "error"
                                   for event in seen), seen
                    assert seen[-1]["data"]["exit_code"] == 0, seen
                    print("Gap: witness saw error → done; reconnect snapshot was done; no error replay before finished", flush=True)
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=5)
            hc("server", "stop", "--json")


if __name__ == "__main__":
    main()
