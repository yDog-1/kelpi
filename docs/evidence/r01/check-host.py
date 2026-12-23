#!/usr/bin/env python3
"""Exercise the installed relay against a disposable, loopback-only Core/Pi/SSH host."""

from contextlib import contextmanager
import hashlib
from http.server import ThreadingHTTPServer
import json
import os
from pathlib import Path
import shlex
import shutil
import socket
import stat
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Event, Thread
import uuid

HERE = Path(__file__).resolve().parent
RELAY = HERE.parents[2] / "host/kelpi-relay"
sys.path.insert(0, str(HERE.parent / "s05"))
import host
from fixture import DATA, Peer, read_frame


class Fixture(host.LiveFixture):
    def validate_socket(self):
        runtime = self.root / "runtime"
        if (self.env.get("HC_SOCKET") != str(runtime / "core.sock")
                or runtime.resolve() != runtime or runtime.stat().st_mode & 0o077):
            raise RuntimeError("Refusing non-fixture HC_SOCKET")
        return runtime / "core.sock"

    def require_private_core(self):
        path = self.validate_socket()
        info = path.lstat()
        if info.st_uid != os.getuid() or not stat.S_ISSOCK(info.st_mode):
            raise RuntimeError("Fixture Core did not create its own Unix socket")
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as peer:
            peer.settimeout(2)
            peer.connect(str(path))
            pid, uid, _ = struct.unpack("3i", peer.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, 12))
            if pid != self.core_pid or uid != os.getuid():
                raise RuntimeError("Fixture Core socket points to another process")

    def hc(self, *args):
        self.require_private_core()
        return host.run(self.core, *args, env=self.env, cwd=self.root, stdout=subprocess.PIPE).stdout

    def core_call(self, *args):
        return json.loads(self.hc(*args))

    def read_terminal(self, terminal):
        return self.hc("read", terminal).decode()

    def script(self, name, source):
        if name == "dispatch":
            self.require_private_core()
            source = shlex.join(["exec", "env", f"HC_SOCKET={self.validate_socket()}",
                                 sys.executable, "-I", str(self.root / "kelpi-relay"), str(self.root / "relay.json")])
        return super().script(name, source)

    def configure(self, terminal=None, branch=None, core=None):
        path = self.root / "relay.json"
        config = {"core_socket": str(core or self.validate_socket())}
        if terminal is not None:
            config["pi"] = {"terminal": terminal, "socket": str(branch or self.root / "bridge.sock")}
        staging = path.with_suffix(".next")
        staging.touch(mode=0o600, exist_ok=False)
        staging.write_text(json.dumps(config))
        staging.replace(path)

    @contextmanager
    def start(self):
        self.env = host.environment(self.root)
        core_path = self.root / "runtime"
        core_path.mkdir(mode=0o700)
        private_socket = self.validate_socket()
        if private_socket.exists() or private_socket.is_symlink():
            raise RuntimeError("Expected an unused fixture socket")
        core_version = host.run(self.core, "--version", env=self.env, stdout=subprocess.PIPE).stdout.strip()
        assert core_version == b"hc 0.1.23", core_version
        assert hashlib.sha256(Path(host.PI).read_bytes()).hexdigest() == host.PI_HASH
        cfg = self.root / "config/herdr-core"
        cfg.mkdir(parents=True)
        (cfg / "config.toml").write_text("notes = false\n")
        shutil.copy2(RELAY, self.root / "kelpi-relay")
        self.core_pid = json.loads(host.run(self.core, "server", "start", env=self.env, cwd=self.root,
                                            stdout=subprocess.PIPE).stdout)["pid"]
        self.require_private_core()
        try:
            with ThreadingHTTPServer(("127.0.0.1", 0), host.Model) as model:
                self.model = model
                model.calls = 0
                model.release = Event()
                model.release.set()
                Thread(target=model.serve_forever, daemon=True).start()
                try:
                    self.terminal, self.session_id, _ = self.start_pi("configured", True)
                    self.fallback, _, _ = self.start_pi("unconfigured", False)
                    self.configure(self.terminal)
                    with self.ssh():
                        yield
                finally:
                    model.shutdown()
        finally:
            self.hc("server", "stop")

    def ssh_command(self, command, key=None):
        pins = self.root / "known_hosts"
        pins.write_text(f"[127.0.0.1]:{self.port} ssh-rsa {key or self.host_key}\n")
        return ["ssh", "-F", "/dev/null", "-T", "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes",
                "-o", "IdentityAgent=none", "-o", "StrictHostKeyChecking=yes", "-o", "ConnectTimeout=5",
                "-o", "GlobalKnownHostsFile=/dev/null", "-o", f"UserKnownHostsFile={pins}",
                "-i", str(self.root / "client"), "-p", str(self.port), f"{self.user}@127.0.0.1", command]

    def execute(self, command, input_line=b"", key=None):
        return subprocess.run(self.ssh_command(command, key), input=input_line, capture_output=True, timeout=35)

    def pi(self, request):
        result = self.execute("'kelpi-s05-pi'", json.dumps(request, separators=(",", ":")).encode() + b"\n")
        return result.returncode, [json.loads(line) for line in result.stdout.splitlines()]

    def list_and_get(self, command="'hc' 'connect'"):
        with subprocess.Popen(self.ssh_command(command), stdin=subprocess.PIPE,
                              stdout=subprocess.PIPE) as process:
            try:
                peer = Peer(process)
                peer.stdin.write(peer.request("hello", {"framed": True}) + b"\n")
                peer.stdin.flush()
                assert json.loads(peer.stdout.readline())["result"]["framed"]
                peer.send(0, DATA, peer.request("terminal.list", {}))
                peer.send(0, DATA, peer.request("terminal.get", {"terminal": self.terminal}))
                peer.send(0, DATA, peer.request("terminal.attach", {"terminal": self.fallback, "cols": 80, "rows": 24}))
                replies = {}
                while len(replies) < 3:
                    channel, kind, body = read_frame(peer.stdout)
                    if channel == 0 and kind == DATA:
                        rpc = json.loads(body)
                        if "id" in rpc:
                            replies[rpc["id"]] = rpc["result"]
                assert replies[4]["channel"] > 0, replies[4]
                return replies[2]["terminals"], replies[3]
            finally:
                host.stop(process)


def check(fixture):
    reject = fixture.execute("'hc' 'connect'", key=fixture.wrong_key)
    assert reject.returncode and b"HOST IDENTIFICATION HAS CHANGED" in reject.stderr, reject.stderr
    marker = fixture.root / "must-not-exist"
    for command in ("'hc' 'connect'", "hc connect", "'kelpi-s05-core'", "kelpi-s05-core"):
        reject = fixture.execute(f"{command}; touch {marker}")
        assert reject.returncode == 2 and not marker.exists(), reject
        rows, details = fixture.list_and_get(command)
        assert {row["address"] for row in rows if row["state"] == "live"} == {fixture.terminal, fixture.fallback}
        assert details["state"] == "live" and details["address"] == fixture.terminal
    print("Pinned loopback SSH: hc connect and legacy command list/get/attach; wrong key and compound commands rejected")

    identity_request = {"op": "identity"}
    status, [reply] = fixture.pi(identity_request)
    assert status == 0 and reply["kind"] == "identity" and reply["attachPermit"], reply
    identity = reply["identity"]
    assert identity["pid"] == details["pid"]
    assert identity["sessionId"] == fixture.session_id
    assert identity["startTicks"] == host.ticks(details["pid"])
    token = str(uuid.uuid4())
    prompt = {"op": "prompt-v4", "version": 4, "requestId": "r01-host", "token": token,
              "attachPermit": reply["attachPermit"], "priorToken": None,
              "expected": identity, "text": host.PROMPT}

    for terminal, branch in ((None, None), (fixture.fallback, None),
                             (fixture.terminal, fixture.root / "missing.sock")):
        fixture.configure(terminal, branch)
        for request in (identity_request, prompt):
            status, [error] = fixture.pi(request)
            assert status != 0 and error["kind"] == "error", error
        rows, _ = fixture.list_and_get()
        assert {row["address"] for row in rows} == {fixture.terminal, fixture.fallback}
    assert fixture.model.calls == 0
    print("No Pi mapping, wrong Core PID, and missing bridge: Core remains usable; no prompt forwarded")

    fixture.configure(fixture.terminal)
    bad_ticks = dict(prompt, expected=dict(identity, startTicks="0"))
    bad_session = dict(prompt, expected=dict(identity, sessionId="not-this-session"))
    for request in (bad_ticks, bad_session):
        status, [error] = fixture.pi(request)
        assert status == 0 and error["kind"] == "error", error
    assert fixture.model.calls == 0
    status, events = fixture.pi(prompt)
    assert status == 0 and events[0]["kind"] == "accepted" and events[-1]["kind"] == "settled", events
    assert "".join(row["text"] for row in events if row["kind"] == "delta") == host.RESPONSE
    status, receipt = fixture.pi({"op": "status", "version": 4, "requestId": "r01-host", "token": token})
    assert status == 0 and receipt == events[-1:] and fixture.model.calls == 1, receipt
    print("Matching Core/Pi PID plus pinned start ticks and session: prompt streamed once; fresh relay reads receipt")

    fixture.configure(core=fixture.root / "missing-core.sock")
    reject = fixture.execute("'hc' 'connect'")
    assert reject.returncode and not reject.stdout, reject
    print("Missing configured Core socket: live fixture socket in HC_SOCKET was not used as a fallback")


def main():
    if not __debug__:
        raise SystemExit("Run without Python optimization")
    with TemporaryDirectory(prefix="kelpi-r01-", dir="/tmp") as tmp:
        fixture = Fixture(Path(tmp).resolve())
        with fixture.start():
            check(fixture)


if __name__ == "__main__":
    main()
