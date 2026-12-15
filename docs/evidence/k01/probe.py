#!/usr/bin/env python3
"""Start a loopback-only key-authentication SSH server and run the K01 probe."""
import os
import pwd
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from pathlib import Path


def tool(name):
    path = shutil.which(name)
    if not path:
        raise SystemExit(f"Missing executable: {name}")
    return os.path.realpath(path)


def main():
    if len(sys.argv) != 4:
        raise SystemExit("Usage: probe.py GRADLE MAVEN_REPOSITORY KEYS_SOURCE")
    gradle, repository, keys_source = (str(Path(value).resolve()) for value in sys.argv[1:])
    sshd, keygen, openssl, true = (tool(name) for name in ("sshd", "ssh-keygen", "openssl", "true"))
    user = pwd.getpwuid(os.getuid()).pw_name
    consumer = Path(__file__).resolve().parent / "consumer"
    with tempfile.TemporaryDirectory(prefix="kelpi-k01-") as directory:
        root = Path(directory)
        for name in ("host", "wrong-host"):
            subprocess.run([keygen, "-q", "-t", "rsa", "-b", "3072", "-N", "", "-f", str(root / name)], check=True)
        with (root / "import.pem").open("wb") as output:
            subprocess.run([openssl, "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:3072"],
                           stdout=output, stderr=subprocess.DEVNULL, check=True)
        (root / "import.pem").chmod(0o600)
        (root / "authorized_keys").touch(mode=0o600)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        (root / "config").write_text(f"""Port {port}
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
ForceCommand {true}
AllowTcpForwarding no
AllowAgentForwarding no
PermitTTY no
X11Forwarding no
PermitTunnel no
LogLevel ERROR
""")
        env = os.environ.copy()
        env.update(K01_ROOT=directory, K01_PORT=str(port), K01_USER=user,
                   K01_HOST_KEY=(root / "host.pub").read_text().split()[1],
                   K01_BAD_HOST_KEY=(root / "wrong-host.pub").read_text().split()[1])
        server = subprocess.Popen([sshd, "-D", "-e", "-f", str(root / "config")],
                                  stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            deadline = time.monotonic() + 10
            while True:
                if server.poll() is not None:
                    raise RuntimeError("Isolated sshd failed to start")
                try:
                    with socket.create_connection(("127.0.0.1", port), timeout=0.2):
                        break
                except OSError:
                    if time.monotonic() >= deadline:
                        raise RuntimeError("Isolated sshd did not start")
                    time.sleep(0.1)
            subprocess.run([gradle, "--no-daemon", "-p", str(consumer),
                            f"-PprobeRepository={repository}", f"-PkeysSource={keys_source}", "run"],
                           env=env, check=True)
        finally:
            server.terminate()
            try:
                server.wait(timeout=5)
            except subprocess.TimeoutExpired:
                server.kill()
                server.wait()


if __name__ == "__main__":
    main()
