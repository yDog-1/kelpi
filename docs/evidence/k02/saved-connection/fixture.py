#!/usr/bin/env python3
"""Run a disposable Core and key-only SSH host; print connection details as JSON.

Usage: python3 fixture.py [--port PORT]
The listener is loopback only. Send SIGUSR1 once to rotate the host key on the
same port; a JSON event reports when rotation is ready. SIGINT/SIGTERM stops
the isolated server and removes its private keys.
"""
import argparse
import json
import os
import pwd
import shlex
import shutil
import signal
import socket
import subprocess
import tempfile
import time
from pathlib import Path


def executable(name):
    result = shutil.which(name)
    if not result:
        raise SystemExit(f"Missing executable: {name}")
    return os.path.realpath(result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=0, help="SSH port; 0 selects a free port")
    args = parser.parse_args()
    if not 0 <= args.port <= 65535:
        parser.error("port must be between 0 and 65535")
    host = "127.0.0.1"
    core, sshd, keygen = (executable(n) for n in ("hc", "sshd", "ssh-keygen"))
    version = subprocess.check_output([core, "--version"], text=True).strip()
    if version != "hc 0.1.23":
        raise SystemExit(f"Expected hc 0.1.23, got {version}")
    user = pwd.getpwuid(os.getuid()).pw_name

    def stop(_signum, _frame):
        raise KeyboardInterrupt

    rotate_requested = False

    def rotate(_signum, _frame):
        nonlocal rotate_requested
        rotate_requested = True

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGUSR1, rotate)
    with tempfile.TemporaryDirectory(prefix="kelpi-a02-") as directory:
        root = Path(directory)
        env = {"PATH": os.environ["PATH"], "HOME": directory, "XDG_RUNTIME_DIR": directory,
               "XDG_CONFIG_HOME": directory + "/config", "XDG_DATA_HOME": directory + "/data",
               "XDG_STATE_HOME": directory + "/state", "HC_SOCKET": directory + "/core.sock",
               "TERM": "xterm-256color", "LANG": "C.UTF-8"}
        server = None
        try:
            for name in ("client", "host", "alternate"):
                subprocess.run([keygen, "-q", "-t", "rsa", "-b", "3072", "-N", "", "-f", str(root / name)], check=True)
            subprocess.run([keygen, "-p", "-m", "PKCS8", "-P", "", "-N", "", "-f", str(root / "client")], check=True, stdout=subprocess.DEVNULL)
            (root / "authorized_keys").write_text((root / "client.pub").read_text())
            launch = json.loads(subprocess.check_output(
                [core, "run", "--bg", "--no-parent", "--name", "a02", "--cwd", directory,
                 "/bin/sh", "-c", "exec sleep 86400"], env=env, cwd=directory, text=True, timeout=30))
            wrapper = root / "connect"
            exports = "\n".join(f"export {k}={shlex.quote(v)}" for k, v in env.items())
            command_log = root / "commands"
            wrapper.write_text(f"#!/bin/sh\necho invoked >> {shlex.quote(str(command_log))}\n{exports}\nexec {shlex.quote(core)} connect\n")
            wrapper.chmod(0o700)
            with socket.socket() as sock:
                sock.bind((host, args.port))
                port = sock.getsockname()[1]
            config = root / "sshd_config"
            config.write_text(f'''Port {port}
ListenAddress {host}
HostKey {root}/host
PidFile {root}/sshd.pid
AuthorizedKeysFile {root}/authorized_keys
StrictModes no
UsePAM no
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitEmptyPasswords no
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
LogLevel VERBOSE
''')
            log = root / "sshd.log"
            with log.open("w") as output:
                def start_server():
                    process = subprocess.Popen([sshd, "-D", "-e", "-f", str(config)], stdout=output, stderr=output)
                    try:
                        deadline = time.monotonic() + 10
                        while True:
                            if process.poll() is not None:
                                raise RuntimeError(f"sshd exited: {log.read_text()}")
                            try:
                                with socket.create_connection((host, port), timeout=0.2):
                                    return process
                            except OSError:
                                if time.monotonic() >= deadline:
                                    raise RuntimeError(f"sshd did not start: {log.read_text()}")
                                time.sleep(0.1)
                    except BaseException:
                        process.kill()
                        process.wait()
                        raise

                server = start_server()
                changed_key = (root / "alternate.pub").read_text().split()[1]
                print(json.dumps({"host": host, "port": port, "user": user,
                                  "clientKey": str(root / "client"),
                                  "hostKey": (root / "host.pub").read_text().split()[1],
                                  "changedHostKey": changed_key, "wrongHostKey": changed_key,
                                  "command": str(wrapper), "terminal": launch["address"],
                                  "pid": os.getpid(), "commandLog": str(command_log)}), flush=True)
                rotated = False
                while server.poll() is None:
                    if rotate_requested:
                        rotate_requested = False
                        if not rotated:
                            server.terminate()
                            server.wait(timeout=5)
                            os.replace(root / "alternate", root / "host")
                            server = start_server()
                            rotated = True
                            print(json.dumps({"event": "hostKeyRotated", "port": port}), flush=True)
                    time.sleep(0.1)
                raise RuntimeError(f"sshd exited unexpectedly: {log.read_text()}")
        finally:
            if server is not None and server.poll() is None:
                server.terminate()
                try:
                    server.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    server.kill()
                    server.wait()
            subprocess.run([core, "server", "stop"], env=env, cwd=directory,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=20)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
