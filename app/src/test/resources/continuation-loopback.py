"""Disposable, opt-in OpenSSH fixture. No credentials or SSH config are inherited."""
import base64
import os
from pathlib import Path
import pwd
import select
import shlex
import shutil
import socket
import subprocess
import sys
import time
import types


def run_helper(home):
    argv = shlex.split(os.environ["SSH_ORIGINAL_COMMAND"])
    if argv[:3] != ["python3", "-I", "-c"] or len(argv) < 5:
        return 2
    program = argv[3]
    if not any(program == (home / name).read_text() for name in ("reader.py", "continuation.py")):
        return 2
    sys.argv = argv[3:]
    pwd.getpwuid = lambda _: types.SimpleNamespace(pw_dir=str(home))
    exec(compile(program, "<continuation-fixture>", "exec"), {"__name__": "__main__"})
    return 0


def serve(home):
    sshd = shutil.which("sshd")
    keygen = shutil.which("ssh-keygen")
    if not sshd or not keygen:
        raise RuntimeError("The fixture requires OpenSSH sshd and ssh-keygen")
    subprocess.run([keygen, "-q", "-t", "ed25519", "-N", "", "-f", str(home / "host")],
                   check=True, timeout=10, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    user = pwd.getpwuid(os.geteuid()).pw_name
    (home / "user").write_text(user)
    (home / "host-pin").write_bytes(base64.b64decode((home / "host.pub").read_text().split()[1]))
    force = shlex.join([sys.executable, "-I", str(Path(__file__).resolve()), "helper", str(home)])
    config = home / "sshd.conf"
    config.write_text(f'''HostKey "{home / 'host'}"
AuthorizedKeysFile "{home / 'client.pub'}"
AllowUsers {user}
AuthenticationMethods publickey
PasswordAuthentication no
KbdInteractiveAuthentication no
UsePAM no
PermitRootLogin prohibit-password
PermitTTY no
PermitUserRC no
DisableForwarding yes
PrintMotd no
ForceCommand {force}
LogLevel ERROR
''')
    command = [sshd, "-f", str(config)]
    subprocess.run(command + ["-t"], check=True, timeout=5, stdout=subprocess.DEVNULL)
    children = []
    try:
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            listener.listen()
            print(listener.getsockname()[1], flush=True)
            deadline = time.monotonic() + 60
            # One private sshd subprocess per accepted connection (no system service or readiness probe).
            for _ in range(16):
                ready, _, _ = select.select([listener, sys.stdin], [], [], max(0, deadline - time.monotonic()))
                if listener not in ready or sys.stdin in ready:
                    break
                stream, _ = listener.accept()
                with stream:
                    children.append(subprocess.Popen(command + ["-i"], stdin=stream, stdout=stream,
                                                     stderr=subprocess.DEVNULL))
    finally:
        for child in children:
            if child.poll() is None:
                child.kill()
            child.wait(timeout=5)


if __name__ == "__main__":
    fixture_home = Path(sys.argv[2])
    if sys.argv[1] == "helper":
        sys.exit(run_helper(fixture_home))
    serve(fixture_home)
