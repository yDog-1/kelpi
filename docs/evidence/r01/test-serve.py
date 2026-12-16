#!/usr/bin/env python3
"""Drive the persistent R01 fixture through OpenSSH and a separate Core client."""

from contextlib import contextmanager
import json
import os
from pathlib import Path
import pty
import runpy
import select
import socket
import subprocess
import sys
import uuid

HERE = Path(__file__).resolve().parent
check = runpy.run_path(str(HERE / "check-host.py"))
host = check["host"]
SERVER = [sys.executable, "-B", str(HERE / "serve.py")]


def ready_line(stream):
    assert select.select([stream], [], [], 15)[0], "Timed out waiting for a line"
    return stream.readline()


def read_json(path):
    return json.loads(path.read_text())


@contextmanager
def started(seconds):
    with subprocess.Popen([*SERVER, "run", "--seconds", str(seconds)], stdout=subprocess.PIPE,
                          env=dict(os.environ, HC_SOCKET="/nonexistent/r01-smoke-must-ignore.sock")) as server:
        try:
            line = ready_line(server.stdout)
            assert line, f"Fixture exited: {server.poll()}"
            yield server, Path(os.fsdecode(line).strip())
        finally:
            if server.poll() is None:
                server.terminate()
            assert server.wait(timeout=20) == 0


@contextmanager
def attached(root):
    master, slave = pty.openpty()
    try:
        with subprocess.Popen([*SERVER, "attach", str(root)], stdin=slave, stdout=slave, stderr=slave,
                              start_new_session=True) as peer:
            seen = bytearray()

            def sees(text):
                def read():
                    assert peer.poll() is None, seen[-2000:]
                    if select.select([master], [], [], 0.1)[0]:
                        seen.extend(os.read(master, 65_536))
                    return text.encode() in seen
                host.wait_for(read, f"independent interactive Core client saw {text!r}")

            try:
                sees("synthetic fixture history")
                yield sees
            finally:
                host.stop(peer)
    finally:
        os.close(slave)
        os.close(master)


def prompt(fixture, text):
    status, [identity] = fixture.pi({"op": "identity"})
    assert status == 0 and identity["kind"] == "identity", "Bridge did not return its identity"
    return {"op": "prompt-v4", "version": 4, "requestId": str(uuid.uuid4()), "token": str(uuid.uuid4()),
            "attachPermit": identity["attachPermit"], "priorToken": None,
            "expected": identity["identity"], "text": text}


def wire(request):
    return json.dumps(request, separators=(",", ":")).encode() + b"\n"


def open_bridge(fixture, request):
    child = subprocess.Popen(fixture.ssh_command("'kelpi-s05-pi'"), stdin=subprocess.PIPE,
                             stdout=subprocess.PIPE, bufsize=0)
    with child.stdin as stream:
        stream.write(wire(request))
    return child


def smoke(root):
    assert root.stat().st_mode & 0o777 == 0o700
    for name in ("endpoint.json", "core.json", "client", "client.pkcs8.pem", "host"):
        assert (root / name).stat().st_mode & 0o077 == 0, name
    assert (root / "kelpi-relay").read_bytes() == check["RELAY"].read_bytes()
    public = read_json(root / "endpoint.json")
    meta = read_json(root / "core.json")
    fixture = check["Fixture"](root)
    fixture.port, fixture.user = public["port"], public["user"]
    fixture.host_key, fixture.wrong_key = (public[k].split()[1] for k in ("hostKey", "wrongHostKey"))
    fixture.terminal, fixture.fallback = (meta[k] for k in ("structuredTerminal", "fallbackTerminal"))
    assert public["host"] == "127.0.0.1"
    for name in ("connections", "bridge-requests", "model-calls"):
        assert not host.json_lines(root / name)
    reject = fixture.execute("kelpi-s05-core", key=fixture.wrong_key)
    assert reject.returncode and b"HOST IDENTIFICATION HAS CHANGED" in reject.stderr
    reject = fixture.execute("kelpi-s05-core; exit 0")
    assert reject.returncode == 2 and not host.json_lines(root / "connections")

    key = root / "client.pkcs8.pem"
    assert key.read_bytes().startswith(b"-----BEGIN PRIVATE KEY-----\n")
    args = fixture.ssh_command("kelpi-s05-pi")
    args[args.index("-i") + 1] = str(key)
    identity = subprocess.run(args, input=b'{"op":"identity"}\n', capture_output=True, check=True, timeout=10)
    assert json.loads(identity.stdout)["identity"]["sessionId"] == meta["sessionId"]
    rows, details = fixture.list_and_get()
    assert {row["address"] for row in rows} == {fixture.terminal, fixture.fallback}
    assert details["pid"] == meta["pid"] and host.ticks(details["pid"]) == meta["startTicks"]
    print("Wrong pin and unsupported command rejected before fixed-command logs; PKCS#8 key and both terminals verified")

    with attached(root) as sees:
        lost = prompt(fixture, "R01 smoke lost acknowledgement")
        (root / "drop-next-ack").touch()
        drop = fixture.execute("kelpi-s05-pi", wire(lost))
        assert drop.returncode != 0 and not drop.stdout, drop
        [receipt] = host.json_lines(root / "dropped-acks")
        assert receipt["request"] == lost and receipt["reply"]["kind"] == "accepted", "Wrong drop receipt"
        for field in ("requestId", "token"):
            assert receipt["reply"][field] == lost[field], f"Dropped acknowledgement has the wrong {field}"
        assert not (root / "drop-next-ack").exists()
        host.wait_for(lambda: (root / "fragment-1").exists(), "first model fragment after drop")
        (root / "release-1").touch()
        binding = {key: lost[key] for key in ("version", "requestId", "token")}
        status_request = dict(binding, op="status")

        def settled():
            code, [reply] = fixture.pi(status_request)
            assert code == 0
            return reply if reply["kind"] == "settled" else None

        receipt = host.wait_for(settled, "status recovers original response")
        assert receipt["text"] == "synthetic loopback response 1", "Status did not recover the original response"
        sees("loopback response 1")
        assert [row for row in host.json_lines(root / "bridge-requests") if row["op"] == "prompt-v4"] == [lost]
        calls = host.json_lines(root / "model-calls")
        assert len(calls) == 1 and lost["text"] in json.dumps(calls[0]["messages"]), "Model did not receive exactly one matching prompt"
        assert status_request in host.json_lines(root / "bridge-requests")
        print("Real relay returned accepted, fixture suppressed it once, and fresh status recovered without replay")

        stream = prompt(fixture, "R01 smoke first-fragment barrier")
        with open_bridge(fixture, stream) as child:
            try:
                accepted = json.loads(ready_line(child.stdout))
                assert accepted["kind"] == "accepted", "Drop affected a second prompt"
                partial = json.loads(ready_line(child.stdout))
                assert partial["kind"] == "delta" and partial["text"] == "synthetic ", "Missing first delta"
                host.wait_for(lambda: (root / "fragment-2").exists(), "second model fragment marker")
                assert not select.select([child.stdout], [], [], 0.2)[0], "More than the first fragment escaped the barrier"
                (root / "release-2").touch()
                rest, _ = child.communicate(timeout=10)
                assert child.returncode == 0
                events = [json.loads(line) for line in rest.splitlines()]
                assert events[-1]["kind"] == "settled"
                assert events[-1]["text"] == "synthetic loopback response 2"
            finally:
                host.stop(child)
        sees("loopback response 2")
        assert len(host.json_lines(root / "dropped-acks")) == 1
        assert not (root / "model-timeouts").exists()
        print("Next prompt delivered accepted and first delta; settlement followed release in the same Pi session")

    by_event = {event: {} for event in ("open", "close")}
    for row in host.json_lines(root / "connections"):
        assert row["pid"] not in by_event[row["event"]], row
        by_event[row.pop("event")][row["pid"]] = row
    assert by_event["open"] and by_event["open"] == by_event["close"], by_event


def assert_clean(root, port):
    assert not root.exists(), root
    with socket.socket() as client:
        client.settimeout(1)
        assert client.connect_ex(("127.0.0.1", port)) != 0, "SSH endpoint still accepts connections"


def main():
    assert __debug__
    with started(90) as (_, root):
        smoke(root)
        port = read_json(root / "endpoint.json")["port"]
    assert_clean(root, port)
    with started(3) as (server, root):
        public = read_json(root / "endpoint.json")
        fixture = check["Fixture"](root)
        fixture.port, fixture.user = public["port"], public["user"]
        fixture.host_key = public["hostKey"].split()[1]
        with subprocess.Popen(fixture.ssh_command("kelpi-s05-pi"), stdin=subprocess.PIPE,
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as idle:
            try:
                host.wait_for(lambda: host.json_lines(root / "connections"), "idle fixed command opened", seconds=2)
                assert server.wait(timeout=15) == 0
                idle.wait(timeout=3)
            finally:
                host.stop(idle)
    assert_clean(root, public["port"])
    print("Matched command opens and closes; SIGTERM and deadline cleaned up, including an idle SSH transport")


if __name__ == "__main__":
    main()
