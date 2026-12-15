"""Start private Core, Pi, a fake model, and key-only SSH for the S05 app."""

from contextlib import contextmanager
import hashlib
from http.server import ThreadingHTTPServer
import json
import os
from pathlib import Path
import pty
import select
import shlex
import shutil
import socket
import subprocess
import sys
import threading
import uuid

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "s04-view"))
sys.path.insert(0, str(HERE.parent / "s02"))
from fixture import Fixture as CoreFixture, environment, json_lines, relay, run, stop, wait_for
from probe import BRIDGE, Model, PI, PI_HASH, PROMPT, RESPONSE, RESPONSE_PARTS, ticks

CORE_COMMAND = "kelpi-s05-core"
PI_COMMAND = "kelpi-s05-pi"


def record(root, file, row):
    with (root / file).open("a") as log:
        print(json.dumps(row), file=log)


def read_bridge(root, request):
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as bridge:
        bridge.settimeout(30)
        bridge.connect(str(root / "bridge.sock"))
        bridge.sendall(request)
        with bridge.makefile("rb") as records:
            yield from records


def dispatch(root, core):
    commands = {f"'{word}'": word for word in (CORE_COMMAND, PI_COMMAND)}
    command = commands.get(os.environ.get("SSH_ORIGINAL_COMMAND"))
    if command is None:
        raise SystemExit("Unsupported fixture command")
    record(root, "ssh-commands", command)
    if command == CORE_COMMAND:
        relay(root, core)
        return
    line = sys.stdin.buffer.readline(65_537)
    if len(line) > 65_536 or not line.endswith(b"\n"):
        raise SystemExit("Expected one bounded bridge request")
    request = json.loads(line)
    record(root, "bridge-requests", request)
    hold = root / "hold-prompt"
    if request["op"] == "prompt-v4" and hold.exists():
        (root / "waiting-to-forward-prompt").touch()
        wait_for(lambda: not hold.exists(), "Android driver releases the first prompt", seconds=45)
    for answer in read_bridge(root, line):
        reply = json.loads(answer)
        if (root / "drop-ack").exists() and request["op"] == "prompt-v4" and reply["kind"] == "accepted":
            (root / "dropped-ack").touch()
            return
        if (root / "wrong-token").exists() and request["op"] == "status" and reply["kind"] == "settled":
            reply["token"] = str(uuid.uuid4())
            answer = (json.dumps(reply, separators=(",", ":")) + "\n").encode()
            (root / "served-wrong-token").touch()
        sys.stdout.buffer.write(answer)
        sys.stdout.buffer.flush()


class LiveFixture(CoreFixture):
    @contextmanager
    def start(self, mode):
        assert hashlib.sha256(Path(PI).read_bytes()).hexdigest() == PI_HASH
        self.env = environment(self.root)
        assert run(PI, "--version", env=self.env, stdout=subprocess.PIPE, text=True).stdout.strip() == "1.10.0"
        assert run(self.core, "--version", stdout=subprocess.PIPE, text=True).stdout.strip() == "hc 0.1.23"
        (self.root / "runtime").mkdir(mode=0o700)
        config_dir = self.root / "config/herdr-core"
        config_dir.mkdir(parents=True)
        (config_dir / "config.toml").write_text("notes = false\n")
        if mode == "lost-ack":
            (self.root / "drop-ack").touch()
            (self.root / "hold-prompt").touch()
        with ThreadingHTTPServer(("127.0.0.1", 0), Model) as model:
            self.model = model
            model.calls = 0
            model.release = threading.Event()
            threading.Thread(target=model.serve_forever, daemon=True).start()
            try:
                self.terminal, self.session_id, self.session_path = self.start_pi("configured", True)
                self.fallback, self.fallback_id, _ = self.start_pi("unconfigured", False)
                self.initial = self.bridge_identity()
                address, pid, start = self.identity()
                assert self.initial["pid"] == pid and self.initial["startTicks"] == start
                assert self.initial["sessionId"] == self.session_id and self.initial["leafId"], self.initial
                assert address != self.fallback
                with self.ssh():
                    yield self
            finally:
                model.release.set()
                model.shutdown()
                if (self.root / "runtime/core.sock").exists():
                    run(self.core, "server", "stop", env=self.env, cwd=self.root, stdout=subprocess.DEVNULL)

    def start_pi(self, name, configured):
        cwd = self.root if configured else self.root / name
        cwd.mkdir(exist_ok=True)
        agent = cwd / "agent"
        (agent / "extensions").mkdir(parents=True)
        if configured:
            shutil.copy(BRIDGE, agent / "extensions/bridge.ts")
        (agent / "models.json").write_text(json.dumps({"providers": {"p05-loopback": {
            "baseUrl": f"http://127.0.0.1:{self.model.server_port}/v1", "api": "openai-completions",
            "apiKey": "synthetic", "models": [{"id": "p05-synthetic"}]}}}))
        session = str(uuid.uuid4())
        history = cwd / "session.jsonl"
        with history.open("w") as stream:
            print(json.dumps({"type": "session", "version": 3, "id": session,
                              "timestamp": "2024-01-01T00:00:00.000Z", "cwd": str(cwd)}), file=stream)
            print(json.dumps({"type": "message", "id": "a1b2c3d4", "parentId": None,
                              "timestamp": "2024-01-01T00:00:01.000Z", "message": {"role": "user",
                              "content": "synthetic fixture history", "timestamp": 1704067201000}}), file=stream)
        terminal = self.core_call("run", "--bg", "--no-parent", "--no-notify", "--name", name,
                                  "--cwd", str(cwd), PI, "--offline", "--provider", "p05-loopback",
                                  "--model", "p05-synthetic", "--agent-dir", str(agent), "--session", str(history),
                                  "--no-mcp", "--no-skills", "--no-prompt-templates", "--no-context-files",
                                  "--no-approve", "--no-tools", "--name", name)["address"]
        wait_for(lambda: "synthetic fixture history" in self.read_terminal(terminal), f"{name} Pi startup")
        if configured:
            wait_for(lambda: (cwd / "bridge.sock").exists(), "configured Pi bridge")
        else:
            assert not (cwd / "bridge.sock").exists()
        return terminal, session, history

    def read_terminal(self, terminal):
        return run(self.core, "read", terminal, env=self.env, cwd=self.root,
                   stdout=subprocess.PIPE, text=True).stdout

    def bridge_identity(self):
        return json.loads(next(read_bridge(self.root, b'{"op":"identity"}\n')))["identity"]

    def identity_for(self, terminal):
        result = self.core_call("get", terminal)
        assert result["state"] == "live", result
        return result["address"], result["pid"], ticks(result["pid"])

    def requests(self):
        return json_lines(self.root / "bridge-requests")

    @contextmanager
    def ssh(self):
        wrapper = self.script("dispatch", shlex.join(["exec", sys.executable, "-B", str(Path(__file__).resolve()),
                                                       str(self.root), self.core]))
        for key in ("client", "host"):
            run("ssh-keygen", "-q", "-t", "rsa", "-b", "3072", "-N", "", "-f", self.root / key)
        self.host_key = (self.root / "host.pub").read_text().split()[1]
        self.wrong_key = (self.root / "client.pub").read_text().split()[1]
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            self.port = listener.getsockname()[1]
        config = self.root / "sshd_config"
        config.write_text(f"""Port {self.port}
ListenAddress 127.0.0.1
HostKey {self.root}/host
PidFile {self.root}/sshd.pid
AuthorizedKeysFile {self.root}/client.pub
StrictModes no
UsePAM no
PasswordAuthentication no
KbdInteractiveAuthentication no
AuthenticationMethods publickey
AllowUsers {self.user}
ForceCommand {wrapper}
DisableForwarding yes
PermitTTY no
HostKeyAlgorithms rsa-sha2-512,rsa-sha2-256
PubkeyAcceptedAlgorithms rsa-sha2-512,rsa-sha2-256
PrintMotd no
""")
        with (self.root / "sshd.log").open("w+") as log:
            sshd = subprocess.Popen([str(Path(shutil.which("sshd")).resolve()), "-D", "-e", "-f", config],
                                    stdout=log, stderr=log)
            try:
                def ready():
                    if sshd.poll() is not None:
                        raise RuntimeError((self.root / "sshd.log").read_text())
                    try:
                        with socket.create_connection(("127.0.0.1", self.port), timeout=0.2):
                            return True
                    except OSError:
                        return False
                wait_for(ready, "private key-only SSH")
                yield
            finally:
                stop(sshd)

    @contextmanager
    def observer(self):
        master, slave = pty.openpty()
        try:
            process = subprocess.Popen([self.core, "attach", "--observe", self.terminal], stdin=slave, stdout=slave,
                                       stderr=slave, env=self.env, cwd=self.root, start_new_session=True)
            os.close(slave)
        except BaseException:
            os.close(slave)
            os.close(master)
            raise
        output = bytearray()

        def sees(text):
            def read():
                assert process.poll() is None, output[-2000:]
                if select.select([master], [], [], 0.2)[0]:
                    output.extend(os.read(master, 65_536))
                return text.encode() in output
            wait_for(read, f"herdr observer saw {text!r}")

        try:
            sees("synthetic fixture history")
            yield sees
        finally:
            stop(process)
            os.close(master)


if __name__ == "__main__":
    dispatch(Path(sys.argv[1]), sys.argv[2])
