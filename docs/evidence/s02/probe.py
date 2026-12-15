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
BRIDGE = HERE / "bridge.ts"
RESPONSE_PARTS = ("synthetic ", "loopback response")
RESPONSE = "".join(RESPONSE_PARTS)
PROMPT = "Respond with the synthetic fixture response."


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
        model_request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        assert any(message["role"] == "user" and PROMPT in json.dumps(message["content"])
                   for message in model_request["messages"]), model_request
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
    parser.add_argument("--runner", required=True, help="compiled JVM runner command")
    parser.add_argument("--mode", choices=("complete", "lost-ack", "midstream", "mismatch", "collision", "mutation",
                                           "reattach", "peer-moved", "branch-return"), default="complete")
    args = parser.parse_args()
    if not __debug__:
        raise SystemExit("Run without Python optimization")
    names = ("ssh", "sshd", "ssh-keygen", "python3", "herdr-core")
    binaries = {name: shutil.which(name) for name in names}
    if any(not path for path in binaries.values()):
        raise SystemExit(f"Missing executables: {[name for name, path in binaries.items() if not path]}")
    if not BRIDGE.is_file():
        raise SystemExit("Missing docs/evidence/s02/bridge.ts")
    if not Path(PI).is_file() or hashlib.sha256(Path(PI).read_bytes()).hexdigest() != PI_HASH:
        raise SystemExit("Pinned Pi executable missing or hash mismatch")

    with tempfile.TemporaryDirectory(prefix="s02-") as temp:
        root = Path(temp)
        (root / "mode").write_text(args.mode)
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
                shutil.copy(HERE / "proxy.py", proxy)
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

                return ssh, port

            ssh, port = setup_ssh()

            def exchange(message):
                line = message if isinstance(message, str) else json.dumps(message, separators=(",", ":"), ensure_ascii=False)
                output = subprocess.check_output(ssh, input=line + "\n", env=env, text=True, timeout=10)
                assert output.endswith("\n"), output
                return [json.loads(reply) for reply in output.splitlines()]

            def request(message):
                reply, = exchange(message)
                return reply

            status_query = {"op": "status", "version": 4, "requestId": "s02-probe"}

            def original_status():
                status = request(status_query)
                return status if status["kind"] == "settled" else None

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
                shutil.copy(BRIDGE, agent / "extensions/bridge.ts")
                if args.mode in ("mismatch", "branch-return"):
                    shutil.copy(HERE / "branch-control.ts", agent / "extensions/branch-control.ts")
                if args.mode == "mutation":
                    shutil.copy(HERE / "mutate-prompt.ts", agent / "extensions/mutate-prompt.ts")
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
                observer_master, slave = pty.openpty()
                try:
                    observer = subprocess.Popen([core, "attach", "--observe", terminal], stdin=slave, stdout=slave,
                                                stderr=slave, env=env, cwd=temp, start_new_session=True)
                finally:
                    os.close(slave)
                observe(b"Session Info", session.encode())
                return pid, start, session, fixture_session, terminal

            def observe(*expected):
                output = b""
                deadline = time.monotonic() + 20
                while any(value not in output for value in expected):
                    if time.monotonic() >= deadline or observer.poll() is not None:
                        raise RuntimeError(f"observer did not receive {expected!r}: {output[-4000:]!r}")
                    readable, _, _ = select.select([observer_master], [], [], 0.5)
                    if readable:
                        output += os.read(observer_master, 65536)
                assert observer.poll() is None

            def session_entries():
                content = (root / "session.jsonl").read_text()
                if not content.endswith("\n"):
                    return []
                return [json.loads(line) for line in content.splitlines()]

            def completed_turns(expected):
                entries = session_entries()
                responses = [entry["message"]["content"] for entry in entries
                             if entry.get("message", {}).get("role") == "assistant"]
                return entries if sum(RESPONSE in json.dumps(response) for response in responses) == expected else None

            pid, start, session, fixture_session, terminal = setup_pi()
            identity = request({"op": "identity"})["identity"]
            assert identity["pid"] == pid and identity["startTicks"] == start and identity["sessionId"] == session, identity
            assert "leafId" in identity and ticks(pid) == start
            assert identity["leafId"] and session == fixture_session, (identity, session, fixture_session)

            test_prompt = json.dumps({"op": "prompt-v4", "version": 4, "requestId": "duplicate-test",
                                      "token": str(uuid.uuid4()), "priorToken": None, "text": "duplicate JSON test", "expected": identity},
                                     separators=(",", ":"))
            duplicate = '{"op":"identity",' + test_prompt[1:]
            assert request(duplicate) == {"kind": "error", "error": "invalid input"}

            hostkey = (root / "host.pub").read_text().split()[1]
            runner_mode = "complete" if args.mode == "branch-return" else args.mode
            runner = shlex.split(args.runner) + [str(root), str(port),
                        pwd.getpwuid(os.getuid()).pw_name, hostkey, str(pid), start,
                        session, identity["leafId"], runner_mode, terminal]
            process = subprocess.Popen(runner, cwd=HERE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
            try:
                def partial():
                    if process.poll() is not None:
                        raise RuntimeError("adapter exited before partial: " + process.stdout.read())
                    return (root / "partial").exists()
                wait_for(partial, "Kotlin adapter checkpoint", timeout=40)
                if args.mode in ("lost-ack", "mismatch"):
                    assert (root / "dropped-ack").exists()
                if args.mode == "midstream":
                    assert (root / "dropped-midstream").exists()
                wait_for(lambda: model.calls == 1, "synthetic model call")
                status_query["token"] = (root / "submitted-token").read_text()
                if args.mode == "collision":
                    hc("send", terminal, PROMPT)
                    wait_for(lambda: (root / "collision-interrupted").exists(), "same-text input interrupted streaming")
                model.release.set()
                if args.mode in ("collision", "mutation"):
                    expected_calls = 2 if args.mode == "collision" else 1
                    wait_for(lambda: model.calls == expected_calls, "all expected prompts reached model")
                    observe(RESPONSE.encode())
                    entries = wait_for(lambda: completed_turns(expected_calls), "Pi persisted the full replies")
                    assert request(status_query)["kind"] == "error"
                    (root / "settled").touch()
                    out, _ = process.communicate(timeout=40)
                    if process.returncode:
                        raise RuntimeError(f"adapter exited {process.returncode}: {out}")
                    user = [entry for entry in entries if entry.get("message", {}).get("role") == "user"]
                    assert len(user) == expected_calls, user
                    if args.mode == "collision":
                        assert PROMPT in json.dumps(user[-1]["message"]["content"])
                    custom = [entry for entry in entries if entry.get("customType") == "kelpi-s02-prompt"]
                    assert len(custom) == 1 and custom[0]["content"] == PROMPT
                    actual_token = custom[0]["details"]["token"]
                    expected_token = "replaced-by-another-hook" if args.mode == "mutation" else status_query["token"]
                    assert actual_token == expected_token and model.calls == expected_calls
                    after = request({"op": "identity"})["identity"]
                    assert (after["pid"], after["startTicks"], after["sessionId"]) == (pid, start, session)
                    assert observer.poll() is None and ticks(pid) == start
                    print(out, end="", flush=True)
                    return
                status = wait_for(original_status, "settled Pi status")
                assert set(status) == {"kind", "version", "requestId", "token", "acceptedIdentity", "settledIdentity", "text"}, status
                assert status["version"] == 4 and status["token"] == status_query["token"], status
                assert status["acceptedIdentity"] == identity, status
                if runner_mode == "complete":
                    receipt_path = root / "stream-receipt"
                    wait_for(receipt_path.exists, "stream settlement receipt")
                    assert json.loads(receipt_path.read_text()) == status
                current = status["settledIdentity"]
                assert (current["pid"], current["startTicks"], current["sessionId"]) == (pid, start, session), status
                assert current["leafId"] and current["leafId"] != identity["leafId"], status
                assert status["requestId"] == "s02-probe" and status["text"] == RESPONSE, status
                assert request({**status_query, "token": str(uuid.uuid4())})["kind"] == "error"
                observe(RESPONSE.encode())
                (root / "settled").touch()
                if args.mode == "peer-moved":
                    wait_for(lambda: (root / "first-confirmed").exists(), "first confirmed reply")
                    hc("send", terminal, PROMPT)
                    wait_for(lambda: completed_turns(2), "peer's reply")
                    wait_for(lambda: request(status_query).get("error") == "stale settled run", "peer moved Pi's branch")
                    (root / "peer-finished").touch()

                    def stale_refused():
                        if process.poll() is not None:
                            raise RuntimeError("adapter exited before stale rejection: " + process.stdout.read())
                        return (root / "stale-refused").exists()

                    wait_for(stale_refused, "stale rejection and read-only refresh")
                    assert model.calls == 2
                    assert sum(entry.get("customType") == "kelpi-s02-prompt" for entry in session_entries()) == 1
                    (root / "send-again").touch()
                if args.mode == "mismatch":
                    wait_for(lambda: (root / "faults-checked").exists(), "adapter rejected invalid replies")
                    hc("send", terminal, "/s02-branch a1b2c3d4")
                    wait_for(lambda: request(status_query).get("error") == "stale settled run", "Pi changed branches")
                    moved = request({"op": "identity"})["identity"]
                    assert (moved["pid"], moved["startTicks"], moved["sessionId"]) == (pid, start, session), moved
                    assert moved["leafId"] != current["leafId"], moved
                    (root / "branch-moved").touch()
                out, _ = process.communicate(timeout=40)
                if process.returncode:
                    raise RuntimeError(f"adapter exited {process.returncode}: {out}")
                print(out, end="")
                after = request({"op": "identity"})["identity"]
                assert (after["pid"], after["startTicks"], after["sessionId"]) == (pid, start, session)
                entries = session_entries()
                prompts = [entry for entry in entries if entry.get("customType") == "kelpi-s02-prompt"]
                expected_prompts = 2 if args.mode in ("reattach", "peer-moved") else 1
                expected_calls = expected_prompts + (args.mode == "peer-moved")
                assert len(prompts) == expected_prompts and prompts[0]["details"]["token"] == status_query["token"]
                assert len({entry["details"]["token"] for entry in prompts}) == expected_prompts
                assert model.calls == expected_calls and completed_turns(expected_calls)
                if args.mode == "reattach":
                    new_attach = request({"op": "identity"})
                    attempt = {"op": "prompt-v4", "version": 4, "requestId": "refusal-check",
                               "token": str(uuid.uuid4()), "priorToken": None, "text": PROMPT, "expected": after}
                    assert request(attempt)["kind"] == "error"
                    assert request({**attempt, "attachPermit": str(uuid.uuid4())})["kind"] == "error"
                    assert request({**attempt, "attachPermit": new_attach["attachPermit"],
                                    "requestId": "explicit-follow-up"})["kind"] == "error"
                    assert request({**attempt, "attachPermit": new_attach["attachPermit"],
                                    "token": prompts[-1]["details"]["token"]})["kind"] == "error"
                    assert model.calls == expected_calls and session_entries() == entries
                if args.mode == "branch-return":
                    attach = request({"op": "identity"})
                    assert attach["identity"] == current
                    hc("send", terminal, f"/s02-branch {prompts[0]['id']}")
                    wait_for(lambda: request(status_query).get("error") == "stale settled run", "Pi left the settled leaf")
                    # Pi restores the selected custom prompt to the editor. Clear it without submitting.
                    hc("keys", terminal, "end", "ctrl+u")
                    hc("send", terminal, f"/s02-branch {current['leafId']}")
                    assert wait_for(original_status, "Pi returned to the settled leaf") == status

                    def send_prompt(prior_token, **fields):
                        return exchange({"op": "prompt-v4", "version": 4, "requestId": str(uuid.uuid4()),
                                         "token": str(uuid.uuid4()), "text": PROMPT, "expected": current,
                                         "priorToken": prior_token, **fields})

                    for source, fields in (("attachment", {"prior_token": None, "attachPermit": attach["attachPermit"]}),
                                           ("continuation", {"prior_token": status["token"]})):
                        replies = send_prompt(**fields)
                        assert replies == [{"kind": "error", "error": "stale attachment"}], (
                            f"old {source} after branch return: {[reply['kind'] for reply in replies]}")
                    assert model.calls == 1 and session_entries() == entries

                    fresh = request({"op": "identity"})
                    assert fresh["identity"] == current and fresh["attachPermit"] != attach["attachPermit"]

                    def require_settlement(replies):
                        assert replies[0]["kind"] == "accepted" and replies[-1]["kind"] == "settled", replies
                        assert replies[-1]["token"] == replies[0]["token"] and replies[-1]["text"] == RESPONSE, replies
                        return replies[-1]

                    status = require_settlement(send_prompt(None, attachPermit=fresh["attachPermit"]))
                    current = status["settledIdentity"]
                    require_settlement(send_prompt(status["token"]))
                    expected_prompts = expected_calls = 3
                    assert model.calls == expected_calls and completed_turns(expected_calls)
                    assert sum(entry.get("customType") == "kelpi-s02-prompt" for entry in session_entries()) == expected_prompts
                assert observer.poll() is None and ticks(pid) == start
                print(f"PASS {args.mode}: original Pi and observer remained live; {expected_prompts} bridge prompts, "
                      f"{expected_calls} model calls")
            finally:
                if process.poll() is None:
                    process.kill()
                    process.wait()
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
