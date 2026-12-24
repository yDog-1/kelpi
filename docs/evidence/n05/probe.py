import contextlib
import http.client
import importlib.util
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread


def load_n01():
    path = pathlib.Path(__file__).resolve().parents[1] / "n01" / "probe.py"
    spec = importlib.util.spec_from_file_location("n01_probe", path)
    module = importlib.util.module_from_spec(spec)
    bytecode = sys.dont_write_bytecode
    try:
        sys.dont_write_bytecode = True
        spec.loader.exec_module(module)
    finally:
        sys.dont_write_bytecode = bytecode
    return module


n01 = load_n01()


@contextlib.contextmanager
def serve(handler):
    with ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            yield server
        finally:
            server.shutdown()
            thread.join()


class Sink(BaseHTTPRequestHandler):
    def do_POST(self):
        self.server.received.append(self.rfile.read(int(self.headers["Content-Length"])))
        self.send_response(204)
        self.end_headers()

    def log_message(self, *args):
        pass


@contextlib.contextmanager
def connect(options, terminal, sink_port, probe_id):
    with subprocess.Popen([n01.CORE, "connect"], **options, stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE, bufsize=0) as process:
        try:
            yield Collector(process, terminal, sink_port, probe_id)
        finally:
            process.terminate()
            try:
                process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=5)


class Collector:
    def __init__(self, process, terminal, sink_port, probe_id):
        self.process = process
        self.sink_port = sink_port
        self.probe_id = probe_id
        self.snapshot = n01.rpc(process, "events.subscribe", {"terminal": terminal})
        self.working = False

    def until(self, kind, state=None):
        deadline = time.monotonic() + 8
        while True:
            message = n01.receive(self.process, deadline)
            if message.get("method") != "event":
                continue
            event = message["params"]
            if event["seq"] <= self.snapshot["seq"]:
                continue
            event_type = event["type"]
            status = (event["data"].get("status") or {}) if event_type == "status" else {}
            if status.get("app") == "pi":
                if self.working and status["state"] == "done":
                    self.post_completion()
                self.working = status["state"] == "working"
            if event_type == kind and (state is None or status.get("state") == state):
                return event

    def post_completion(self):
        payload = json.dumps({"id": self.probe_id, "kind": "completion"}).encode()
        with contextlib.closing(http.client.HTTPConnection("127.0.0.1", self.sink_port, timeout=8)) as client:
            client.request("POST", "/", payload, {"Content-Type": "application/json"})
            with client.getresponse() as response:
                assert response.status == 204, response.status


def check(core, options, terminal, sink):
    received = sink.received
    probe_id = uuid.uuid4().hex
    expected = [json.dumps({"id": probe_id, "kind": "completion"}).encode()]
    with connect(options, terminal, sink.server_port, probe_id) as live:
        core("send", terminal, "/probe-confirm")
        blocked = live.until("status", "blocked")["data"]["status"]
        assert blocked["app"] == "pi" and blocked["kind"] == "permission"
        assert blocked["msg"] == "Synthetic confirmation"
        core("keys", terminal, "esc")
        live.until("status", "idle")
        assert received == [], received
        print("Confirmation: Pi reported blocked/permission; sink received nothing")

        core("send", terminal, "synthetic-success")
        assert live.until("status", "working")["data"]["status"]["app"] == "pi"
        assert received == [], received
        assert live.until("status", "done")["data"]["status"]["app"] == "pi"
        assert received == expected, received

        with connect(options, terminal, sink.server_port, probe_id) as fresh:
            assert fresh.snapshot["terminals"][0]["status"]["state"] == "done"
            assert received == expected, received
            core("keys", terminal, "ctrl+d")
            assert fresh.until("finished")["data"]["exit_code"] == 0
            assert live.until("finished")["data"]["exit_code"] == 0
            assert received == expected, received

    print(f"Completion: sink received exactly one body: {received[0].decode()}")
    print("Fresh done snapshot and subsequent exit: no additional alert")


def main():
    with tempfile.TemporaryDirectory(prefix="kelpi-n05-") as temp:
        root = pathlib.Path(temp)
        for name in ("run", "state", "config", "agent", "sessions"):
            (root / name).mkdir()
        env = dict(PATH=os.environ["PATH"], HOME=temp, SHELL="/bin/sh", TERM="xterm-256color",
                   HC_SOCKET=str(root / "core.sock"), HC_SESSION=root.name, HC_SETTLE_MS="0",
                   XDG_RUNTIME_DIR=str(root / "run"), XDG_STATE_HOME=str(root / "state"),
                   XDG_CONFIG_HOME=str(root / "config"))
        options = dict(cwd=temp, env=env)
        assert subprocess.check_output([n01.PI, "--version"], **options, timeout=8).strip() == b"1.10.0"
        assert subprocess.check_output([n01.CORE, "--version"], **options, timeout=8).strip() == b"hc 0.1.23"

        def core(*args):
            return subprocess.check_output([n01.CORE, *args], **options, timeout=8)

        with serve(n01.Model) as model, serve(Sink) as sink:
            sink.received = []
            addon = root / "dialog.ts"
            addon.write_text('''export default function(pi) {
  pi.registerCommand("probe-confirm", {handler: async (_args, ctx) => {
    await ctx.ui.confirm("Synthetic confirmation", "Confirm fixture");
  }});
}''')
            models = {"providers": {"stub": {"baseUrl": f"http://127.0.0.1:{model.server_port}/v1",
                      "api": "openai-completions", "apiKey": "fixture", "models": [{"id": "fixture"}]}}}
            (root / "agent" / "models.json").write_text(json.dumps(models))
            (root / "agent" / "settings.json").write_text('{"retry":{"enabled":false}}')
            try:
                terminal = json.loads(core("run", "--bg", "--no-parent", "--json", n01.PI,
                                           "--offline", "--agent-dir", str(root / "agent"),
                                           "--session", str(root / "sessions" / "fixture.jsonl"),
                                           "--no-extensions", "--no-mcp", "--no-skills",
                                           "--no-prompt-templates", "--no-context-files", "--no-approve",
                                           "-e", str(addon), "--provider", "stub", "--model", "fixture"))["address"]

                def pi_is_idle():
                    status = json.loads(core("get", terminal, "--json")).get("status") or {}
                    return status if status.get("state") == "idle" else None

                assert n01.wait_for(pi_is_idle, "Pi idle")["app"] == "pi"
                check(core, options, terminal, sink)
            finally:
                core("server", "stop", "--json")


if __name__ == "__main__":
    main()
