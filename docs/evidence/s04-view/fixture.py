"""Private Core/SSH fixture and recorder for the S04 UI replay."""

from contextlib import contextmanager
import hashlib
import itertools
import json
import os
from pathlib import Path
import pwd
import shlex
import shutil
import socket
import struct
import subprocess
import sys
import threading
import time

HEADER = struct.Struct("<IBI")
GRID = struct.Struct("<HH")
DATA, CREDIT, CLOSE, RESIZE, AUTOMATIC_INPUT = 0, 1, 2, 3, 6
HERE = Path(__file__).resolve().parent


def wait_for(check, description, seconds=15):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if value := check():
            return value
        time.sleep(0.10)
    raise AssertionError(f"Timed out: {description}")


def read_frame(stream):
    header = stream.read(HEADER.size)
    if not header:
        return None
    channel, kind, length = HEADER.unpack(header)
    assert length <= 16 * 1024 * 1024
    body = stream.read(length)
    assert len(body) == length
    return channel, kind, body


def frame(channel, kind, body):
    return HEADER.pack(channel, kind, len(body)) + body


def json_lines(path):
    if not path.exists():
        return []
    return [json.loads(line) for line in path.read_bytes().splitlines(keepends=True) if line.endswith(b"\n")]


def run(*args, **kwargs):
    return subprocess.run(args, check=True, timeout=30, **kwargs)


def environment(root):
    return {
        "PATH": str(root) + os.pathsep + os.environ["PATH"],
        "HOME": str(root),
        "LANG": "C.UTF-8",
        "TERM": "xterm-256color",
        "XDG_RUNTIME_DIR": str(root / "runtime"),
        "XDG_CONFIG_HOME": str(root / "config"),
        "XDG_STATE_HOME": str(root / "state"),
        "XDG_CACHE_HOME": str(root / "cache"),
        "XDG_DATA_HOME": str(root / "data"),
        "HC_SOCKET": str(root / "runtime" / "core.sock"),
        "PS1": "S04 SHELL> ",
    }


def stop(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()


class Fixture:
    def __init__(self, root):
        self.root = root
        self.core = str(Path(shutil.which("hc")).resolve())
        self.user = pwd.getpwuid(os.getuid()).pw_name
        self.terminal = None

    def core_call(self, *args):
        return json.loads(run(self.core, *args, env=environment(self.root),
                              cwd=self.root, stdout=subprocess.PIPE).stdout)

    def details(self):
        result = self.core_call("get", self.terminal)
        assert result["state"] == "live", result
        return result

    def identity(self):
        terminal = self.details()
        pid = terminal["pid"]
        start = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[19]
        return terminal["address"], pid, start

    def wire(self):
        return json_lines(self.root / "android-wire.jsonl")

    def events(self):
        return json_lines(self.root / "tui-events.jsonl")

    def script(self, name, source):
        dest = self.root / name
        dest.write_text("#!/bin/sh\n" + source + "\n")
        dest.chmod(0o700)
        return dest

    @contextmanager
    def start(self):
        version = run(self.core, "--version", stdout=subprocess.PIPE, text=True).stdout.strip()
        assert version == "hc 0.1.23", version
        with open(self.core, "rb") as executable:
            print(f"Core {version}, SHA-256 {hashlib.file_digest(executable, 'sha256').hexdigest()}", flush=True)
        (self.root / "runtime").mkdir(mode=0o700)
        config = self.root / "config" / "herdr-core"
        config.mkdir(parents=True)
        (config / "config.toml").write_text("notes = false\n")
        self.script("check-shell", "printf '\\033[48;2;133;67;147m SHELL PROOF \\033[0m\\n'\necho ready >> shell-proof")
        self.script("tui", f"exec {sys.executable} {shlex.quote(str(HERE / 'fixture_tui.py'))}")
        relay = self.script("connect", shlex.join(["exec", sys.executable, str(HERE / "fixture.py"),
                                                    str(self.root), self.core]))
        for key in ("client", "host"):
            run("ssh-keygen", "-q", "-t", "rsa", "-b", "3072", "-N", "", "-f", self.root / key)
        self.host_key = (self.root / "host.pub").read_text().split()[1]
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            self.port = sock.getsockname()[1]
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
ForceCommand {relay}
DisableForwarding yes
PermitTTY no
HostKeyAlgorithms rsa-sha2-512,rsa-sha2-256
PubkeyAcceptedAlgorithms rsa-sha2-512,rsa-sha2-256
PrintMotd no
""")
        try:
            self.terminal = self.core_call("run", "--bg", "--no-parent", "--no-notify", "--name", "s04-view",
                                           "--cwd", str(self.root), "/bin/sh", "-i")["address"]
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

                    wait_for(ready, "private sshd")
                    yield self
                finally:
                    stop(sshd)
        finally:
            if self.terminal:
                run(self.core, "server", "stop", env=environment(self.root), cwd=self.root, stdout=subprocess.DEVNULL)

    @contextmanager
    def peer(self, columns, rows):
        process = subprocess.Popen([self.core, "connect"], cwd=self.root, env=environment(self.root),
                                   stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        peer = Peer(process)
        try:
            channel = peer.attach(self.terminal, columns, rows)
            yield lambda cols, lines: peer.send(channel, RESIZE, GRID.pack(cols, lines))
        finally:
            stop(process)


class Peer:
    def __init__(self, process):
        self.stdin = process.stdin
        self.stdout = process.stdout
        self.ids = itertools.count(1)

    def send(self, channel, kind, body):
        self.stdin.write(frame(channel, kind, body))
        self.stdin.flush()

    def request(self, method, params):
        return json.dumps({"jsonrpc": "2.0", "id": next(self.ids), "method": method, "params": params}).encode()

    def attach(self, terminal, cols, rows):
        self.stdin.write(self.request("hello", {"framed": True}) + b"\n")
        self.stdin.flush()
        assert json.loads(self.stdout.readline())["result"]["framed"]
        self.send(0, DATA, self.request("terminal.attach", {"terminal": terminal, "cols": cols, "rows": rows}))
        while response := read_frame(self.stdout):
            channel, kind, body = response
            if channel == 0 and kind == DATA and (rpc := json.loads(body)).get("id") == 2:
                return rpc["result"]["channel"]
        raise AssertionError("Peer disconnected during attach")


def relay(root, core):
    process = subprocess.Popen([core, "connect"], cwd=root, env=environment(root),
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    log_path = root / "android-wire.jsonl"
    resize_probe = root / "resize-probe"

    def record_frame(direction, channel, kind, body):
        with log_path.open("a") as log:
            print(json.dumps([direction, channel, kind, body.hex()]), file=log)

    def pipe(direction, source, destination):
        try:
            destination.write(source.readline())
            destination.flush()
            while record := read_frame(source):
                channel, kind, body = record
                if direction == "core" and channel > 0 and kind == DATA and resize_probe.exists():
                    grid = resize_probe.read_bytes()
                    resize_probe.unlink()
                    query = b"\x1bP$qs\x1b\\"  # Read the renderer's right margin after applying the grid.
                    record_frame("injected", channel, RESIZE, grid)
                    destination.write(frame(channel, RESIZE, grid) + frame(channel, DATA, query))
                if channel > 0 and (direction == "app" or kind in (RESIZE, CLOSE)) and kind != CREDIT:
                    record_frame(direction, channel, kind, body)
                destination.write(frame(channel, kind, body))
                destination.flush()
        except BrokenPipeError:
            pass
        finally:
            if direction == "app":
                destination.close()

    inbound = threading.Thread(target=pipe, args=("app", sys.stdin.buffer, process.stdin), daemon=True)
    inbound.start()
    try:
        pipe("core", process.stdout, sys.stdout.buffer)
    finally:
        stop(process)


if __name__ == "__main__":
    relay(Path(sys.argv[1]), sys.argv[2])
