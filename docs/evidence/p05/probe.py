#!/usr/bin/env python3
"""Probe a disposable interactive Pi bridge over pinned loopback SSH."""
import argparse
import hashlib
import json
import os
import pwd
import pty
import re
import select
import selectors
import shlex
import shutil
import socket
import subprocess
import tempfile
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

PI = "/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi"
PI_HASH = "55b700996ae5b4c6bc4e6f24dfe85a02326198b49d9b3b69fec1231eaeb6e6a4"
HERE = Path(__file__).resolve().parent
RESPONSE_PARTS = ("synthetic ", "loopback response")
RESPONSE = "".join(RESPONSE_PARTS)


def wait_for(fn, description, timeout=20):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = fn()
        if value:
            return value
        time.sleep(0.1)
    raise TimeoutError(description)


def ticks(pid):
    return Path(f"/proc/{pid}/stat").read_text().rsplit(") ", 1)[1].split()[19]


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        self.rfile.read(int(self.headers["Content-Length"]))
        self.server.calls += 1
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()
        deltas = [({"role": "assistant", "content": part}, None) for part in RESPONSE_PARTS]
        for delta, finish in [*deltas, ({}, "stop")]:
            chunk = {"id": "synthetic", "object": "chat.completion.chunk", "created": 1,
                     "model": "p05-synthetic", "choices": [{"index": 0, "delta": delta, "finish_reason": finish}]}
            self.wfile.write(f"data: {json.dumps(chunk)}\n\n".encode())
            self.wfile.flush()
            if delta.get("content") == RESPONSE_PARTS[0]:
                if not self.server.release.wait(20):
                    return
        self.wfile.write(b"data: [DONE]\n\n")
        self.wfile.flush()

    def log_message(self, *args):
        pass


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stream-drop", action="store_true")
    parser.add_argument("--complete", action="store_true")
    parser.add_argument("--observer", action="store_true")
    args = parser.parse_args()
    if not __debug__:
        raise SystemExit("Run without Python optimization")
    names = ("ssh", "sshd", "ssh-keygen", "python3", "herdr-core")
    binaries = {name: shutil.which(name) for name in names}
    if any(not path for path in binaries.values()):
        raise SystemExit(f"Missing executables: {[name for name, path in binaries.items() if not path]}")
    if not (HERE / "bridge.ts").is_file():
        raise SystemExit("Missing docs/evidence/p05/bridge.ts")
    if not Path(PI).is_file() or hashlib.sha256(Path(PI).read_bytes()).hexdigest() != PI_HASH:
        raise SystemExit("Pinned Pi executable missing or hash mismatch")

    with tempfile.TemporaryDirectory(prefix="p05-") as temp:
        root = Path(temp)
        env = {"PATH": "/usr/bin:/bin", "HOME": temp, "SHELL": "/bin/sh", "TERM": "xterm-256color",
               "LANG": "C.UTF-8", "HC_SOCKET": str(root / "core.sock"), "XDG_RUNTIME_DIR": temp,
               "XDG_CONFIG_HOME": temp + "/config", "XDG_DATA_HOME": temp + "/data",
               "XDG_STATE_HOME": temp + "/state"}
        core = binaries["herdr-core"]
        sshd = None
        model = None
        observer = None
        observer_master = None
        process = None

        def hc(*parts):
            return subprocess.check_output([core, *parts], cwd=temp, env=env, text=True, timeout=30)

        try:
            def setup_ssh():
                nonlocal sshd
                for key in ("client", "host"):
                    subprocess.run([binaries["ssh-keygen"], "-q", "-t", "rsa", "-b", "3072", "-N", "", "-f", str(root / key)], env=env, check=True)
                (root / "authorized_keys").write_text((root / "client.pub").read_text())
                with socket.socket() as listener:
                    listener.bind(("127.0.0.1", 0))
                    port = listener.getsockname()[1]
                hostkey = (root / "host.pub").read_text().split()
                (root / "known_hosts").write_text(f"[127.0.0.1]:{port} {hostkey[0]} {hostkey[1]}\n")
                proxy = root / "proxy.py"
                proxy.write_text('''import os, socket, sys
s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
s.settimeout(30)
s.connect(os.path.join(os.path.dirname(__file__), "bridge.sock"))
line = sys.stdin.buffer.readline(1048577)
if not line.endswith(b"\\n") or len(line) > 1048576:
    raise ValueError("expected one bounded JSONL request")
import json, time
request = json.loads(line)
fault = request.pop("helperFault", False)
s.sendall((json.dumps(request) + "\\n").encode())
if fault:
    received = b""
    while b"\\n" not in received:
        received += s.recv(1)
    if json.loads(received).get("kind") != "accepted":
        raise ValueError("expected accepted")
    root = os.path.dirname(__file__)
    open(os.path.join(root, "accepted-marker"), "w").close()
    deadline = time.monotonic() + 20
    while not os.path.exists(os.path.join(root, "release-marker")):
        if time.monotonic() > deadline:
            raise TimeoutError("helper barrier")
        time.sleep(.05)
    sys.exit(0)
while True:
    data = s.recv(65536)
    if not data:
        break
    sys.stdout.buffer.write(data)
    sys.stdout.buffer.flush()
''')
                wrapper = root / "proxy"
                wrapper.write_text(f"#!/bin/sh\nexec {shlex.quote(binaries['python3'])} {shlex.quote(str(proxy))}\n")
                wrapper.chmod(0o700)
                user = pwd.getpwuid(os.getuid()).pw_name
                config = root / "sshd_config"
                config.write_text(f'''Port {port}
    ListenAddress 127.0.0.1
    HostKey {root}/host
    PidFile {root}/sshd.pid
    AuthorizedKeysFile {root}/authorized_keys
    StrictModes no
    UsePAM no
    PasswordAuthentication no
    KbdInteractiveAuthentication no
    PubkeyAuthentication yes
    AuthenticationMethods publickey
    AllowUsers {user}
    PermitRootLogin prohibit-password
    ForceCommand {wrapper}
    AllowTcpForwarding no
    AllowAgentForwarding no
    PermitTTY no
    X11Forwarding no
    PermitTunnel no
    HostKeyAlgorithms rsa-sha2-512,rsa-sha2-256
    PubkeyAcceptedAlgorithms rsa-sha2-512,rsa-sha2-256
    PrintMotd no
    LogLevel ERROR
    ''')
                log = (root / "sshd.log").open("w+")
                sshd = subprocess.Popen([binaries["sshd"], "-D", "-e", "-f", str(config)], env=env, stdout=log, stderr=log)

                def ssh_ready():
                    if sshd.poll() is not None:
                        log.flush()
                        raise RuntimeError("sshd exited: " + (root / "sshd.log").read_text())
                    try:
                        with socket.create_connection(("127.0.0.1", port), timeout=0.2):
                            return True
                    except OSError:
                        return False
                wait_for(ssh_ready, "sshd startup")
                ssh = [binaries["ssh"], "-F", "/dev/null", "-T", "-p", str(port), "-i", str(root / "client"),
                       "-o", "IdentitiesOnly=yes", "-o", "IdentityAgent=none", "-o", "BatchMode=yes",
                       "-o", "StrictHostKeyChecking=yes", "-o", f"UserKnownHostsFile={root / 'known_hosts'}",
                       "-o", "GlobalKnownHostsFile=/dev/null", "-o", "UpdateHostKeys=no",
                       "-o", "ConnectTimeout=5", f"{user}@127.0.0.1", "proxy"]

                return ssh

            ssh = setup_ssh()

            def request(message):
                process = subprocess.Popen(ssh, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env)
                records = []
                pending = b""
                deadline = time.monotonic() + 30
                try:
                    process.stdin.write((json.dumps(message) + "\n").encode())
                    process.stdin.close()
                    with selectors.DefaultSelector() as selector:
                        selector.register(process.stdout, selectors.EVENT_READ)
                        while True:
                            remaining = deadline - time.monotonic()
                            if remaining <= 0 or not selector.select(remaining):
                                raise TimeoutError("SSH bridge response")
                            data = os.read(process.stdout.fileno(), 65536)
                            if not data:
                                break
                            pending += data
                            while b"\n" in pending:
                                line, pending = pending.split(b"\n", 1)
                                record = json.loads(line)
                                records.append(record)
                                if record.get("kind") == "delta":
                                    print(f"delta: {record['text']}", flush=True)
                    if pending:
                        raise ValueError("incomplete JSONL response")
                    code = process.wait(timeout=max(0.1, deadline - time.monotonic()))
                    if code:
                        raise RuntimeError(f"SSH exited {code}: {process.stderr.read().decode(errors='replace')}")
                finally:
                    if process.poll() is None:
                        process.kill()
                        process.wait()
                    process.stdout.close()
                    process.stderr.close()
                if not records or any(record.get("kind") == "error" for record in records):
                    raise AssertionError(records)
                return records

            def setup_pi():
                nonlocal model, observer, observer_master
                assert subprocess.check_output([PI, "--version"], env=env, text=True).strip() == "1.10.0"
                assert subprocess.check_output([core, "--version"], env=env, text=True).strip() == "hc 0.1.23"
                model = ThreadingHTTPServer(("127.0.0.1", 0), Model)
                model.calls = 0
                model.release = threading.Event()
                threading.Thread(target=model.serve_forever, daemon=True).start()
                agent = root / "agent"
                (agent / "extensions").mkdir(parents=True)
                shutil.copy(HERE / "bridge.ts", agent / "extensions/bridge.ts")
                (agent / "models.json").write_text(json.dumps({"providers": {"p05-loopback": {
                    "baseUrl": f"http://127.0.0.1:{model.server_port}/v1", "api": "openai-completions",
                    "apiKey": "synthetic", "models": [{"id": "p05-synthetic"}]}}}))
                fixture_session = str(uuid.uuid4())
                fixture = [
                    {"type": "session", "version": 3, "id": fixture_session, "timestamp": "2024-01-01T00:00:00.000Z", "cwd": temp},
                    {"type": "message", "id": "a1b2c3d4", "parentId": None, "timestamp": "2024-01-01T00:00:01.000Z",
                     "message": {"role": "user", "content": "synthetic fixture history", "timestamp": 1704067201000}},
                ]
                (root / "session.jsonl").write_text("".join(json.dumps(entry) + "\n" for entry in fixture))
                terminal = json.loads(hc("run", "--bg", "--no-parent", "--name", "p05", "--cwd", temp,
                                         PI, "--offline", "--provider", "p05-loopback", "--model", "p05-synthetic",
                                         "--agent-dir", str(agent), "--session", str(root / "session.jsonl"),
                                         "--no-mcp", "--no-skills", "--no-prompt-templates", "--no-context-files",
                                         "--no-approve", "--no-tools", "--name", "kelpi-p05"))["address"]
                def ready():
                    info = json.loads(hc("get", terminal))
                    if ((info.get("foreground") or {}).get("pid") == info["pid"]
                            and (info.get("status") or {}).get("state") == "idle"
                            and "kelpi-p05" in hc("read", terminal)):
                        return info
                    return None
                info = wait_for(ready, "interactive Pi idle")
                pid = info["pid"]
                start = ticks(pid)
                assert "p05-synthetic" in hc("read", terminal)
                hc("send", terminal, "/session")
                def find_session():
                    match = re.search(r"\bID:\s*([0-9a-f-]{36})", hc("read", terminal))
                    return match.group(1) if match else None
                session = wait_for(find_session, "Pi /session")
                wait_for(lambda: (root / "bridge.sock").exists(), "Pi bridge socket")
                if args.observer:
                    observer_master, slave = pty.openpty()
                    try:
                        observer = subprocess.Popen([core, "attach", "--observe", terminal], stdin=slave, stdout=slave, stderr=slave, env=env, cwd=temp, start_new_session=True)
                    finally:
                        os.close(slave)
                    output = b""
                    deadline = time.monotonic() + 20
                    while session.encode() not in output or b"Session Info" not in output:
                        if time.monotonic() >= deadline or observer.poll() is not None:
                            raise RuntimeError("observer did not receive /session")
                        readable, _, _ = select.select([observer_master], [], [], 0.5)
                        if readable:
                            output += os.read(observer_master, 65536)
                    assert observer.poll() is None
                return pid, start, session, fixture_session

            pid, start, session, fixture_session = setup_pi()
            identity = request({"op": "identity"})[0]["identity"]
            assert identity["pid"] == pid and identity["startTicks"] == start and identity["sessionId"] == session, identity
            assert "leafId" in identity and ticks(pid) == start
            assert identity["leafId"] and session == fixture_session, (identity, session, fixture_session)

            def check_recovery():
                nonlocal process
                bad = dict(identity, leafId="wrong-leaf")
                rejected = subprocess.run(ssh, input=json.dumps({"op": "prompt", "expected": bad, "requestId": "bad", "text": "Never send"}) + "\n", text=True, capture_output=True, env=env, timeout=20, check=True)
                assert json.loads(rejected.stdout)["error"] == "stale identity" and model.calls == 0
                process = subprocess.Popen(ssh, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env)
                process.stdin.write((json.dumps({"op": "prompt", "expected": identity, "requestId": "lost-ack", "text": "Respond with the synthetic fixture response.", "helperFault": not args.stream_drop}) + "\n").encode())
                process.stdin.close()
                if args.stream_drop:
                    received = []
                    with selectors.DefaultSelector() as selector:
                        selector.register(process.stdout, selectors.EVENT_READ)
                        pending = b""
                        deadline = time.monotonic() + 20
                        while not any(record.get("kind") == "delta" for record in received):
                            remaining = deadline - time.monotonic()
                            if remaining <= 0 or not selector.select(remaining):
                                raise TimeoutError("first stream delta")
                            data = os.read(process.stdout.fileno(), 65536)
                            if not data:
                                raise EOFError("SSH closed before first delta")
                            pending += data
                            while b"\n" in pending:
                                line, pending = pending.split(b"\n", 1)
                                received.append(json.loads(line))
                    assert received[0]["kind"] == "accepted" and [r["text"] for r in received if r["kind"] == "delta"] == [RESPONSE_PARTS[0]], received
                else:
                    wait_for(lambda: (root / "accepted-marker").exists(), "accepted marker")
                    with selectors.DefaultSelector() as selector:
                        selector.register(process.stdout, selectors.EVENT_READ)
                        assert not selector.select(0.5), "SSH caller received data before disconnect"
                process.kill()
                process.wait(timeout=5)
                if not args.stream_drop:
                    assert process.stdout.read() == b""
                    (root / "release-marker").touch()
                model.release.set()
                def settled():
                    result = request({"op": "status", "requestId": "lost-ack"})[0]
                    return result if result["phase"] == "settled" else None
                recovered = wait_for(settled, "lost-ACK recovery")
                assert recovered["text"] == RESPONSE and model.calls == 1 and ticks(pid) == start
                after = request({"op": "identity"})[0]["identity"]
                assert (after["pid"], after["startTicks"], after["sessionId"]) == (pid, start, session), after
                if observer:
                    assert observer.poll() is None
                    print("PASS independent observer received /session and remained attached through recovery")
                entries = [json.loads(line) for line in (root / "session.jsonl").read_text().splitlines()]
                users = [entry for entry in entries if entry.get("message", {}).get("role") == "user"]
                assert len(users) == 2, users
                print("PASS " + ("mid-stream drop after first delta" if args.stream_drop else "lost ACK, SSH received nothing") + ": fresh status recovered full response; one model call and one new user entry")
                return
            if not args.complete:
                check_recovery()
                return
            model.release.set()
            records = request({"op": "prompt", "expected": identity, "requestId": "p05-first", "text": "Respond with the synthetic fixture response."})
            assert all(r.get("requestId") == "p05-first" for r in records), records
            assert records[0]["kind"] == "accepted" and records[-1]["kind"] == "settled", records
            deltas = [r["text"] for r in records if r["kind"] == "delta"]
            assert deltas and "".join(deltas) == RESPONSE and records[-1]["text"] == RESPONSE, records
            assert ticks(pid) == start
            print(f"First P05 slice: original PID {pid}, start ticks {start}, /session {session}; SSH accepted, streamed and settled {RESPONSE!r}")
        finally:
            try:
                if process and process.poll() is None:
                    process.kill()
                    process.wait(timeout=5)
                if observer and observer.poll() is None:
                    observer.terminate()
                    observer.wait(timeout=5)
            finally:
                try:
                    if observer_master is not None:
                        os.close(observer_master)
                    if model:
                        model.release.set()
                        model.shutdown()
                        model.server_close()
                finally:
                    try:
                        if sshd and sshd.poll() is None:
                            sshd.terminate()
                            sshd.wait(timeout=5)
                    finally:
                        if (root / "core.sock").exists():
                            subprocess.run([core, "server", "stop"], env=env, cwd=temp, stdout=subprocess.DEVNULL,
                                           stderr=subprocess.DEVNULL, timeout=20, check=True)


if __name__ == "__main__":
    main()
