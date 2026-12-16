#!/usr/bin/env python3
"""Run the K02 probe against a dedicated emulator and disposable A02 fixture."""
import argparse
import base64
from concurrent.futures import Future, ThreadPoolExecutor
import io
import json
import os
import signal
import selectors
import shlex
import socket
import subprocess
import sys
import tarfile
import threading
import time
import uuid
from pathlib import Path

HERE = Path(__file__).resolve().parent
PACKAGE = "jp.ydog.kelpi.k02"
STAGE = "no_backup/saved-ssh-keys-v1"
SSH_PORT, KEY_PORT, CONTROL_PORT = 42201, 42202, 42203
PRE_BANNER = b"K02 loopback fixture, waiting before SSH identification\r\n"
CANCEL_WAIT = 8


def require_owned_adb(parser):
    pid = os.environ.get("K02_PRIVATE_ADB_PID", "")
    if not pid.isdecimal() or int(pid) <= 1:
        parser.error("Use the owned private ADB server from emulator-shell.sh")
    listeners = subprocess.check_output(["ss", "-ltnpH"], text=True, timeout=10)
    endpoints = [line for line in listeners.splitlines() if line.split()[3].endswith(":22568")]
    if not endpoints or any(line.split()[3] not in ("127.0.0.1:22568", "[::1]:22568")
                            or f"pid={pid}," not in line for line in endpoints):
        parser.error("The owned ADB PID must listen only on loopback port 22568")


def scan_key(key, *payloads):
    lines = key.splitlines()[1:-1]
    der = base64.b64decode(b"".join(lines), validate=True)
    markers = (key, der, *(line for line in lines if len(line) >= 32))
    if any(marker in payload for marker in markers for payload in payloads):
        raise RuntimeError("Synthetic private-key material found in logs or app data")


def stage_entries(app_data):
    with tarfile.open(fileobj=io.BytesIO(app_data)) as archive:
        for member in archive:
            name = member.name.removeprefix("./")
            if name.startswith(f"{STAGE}/") and name != f"{STAGE}/":
                yield name, archive.extractfile(member).read() if member.isfile() else None


def drip_banner(peer, ready, cancelling, *, limit=30, interval=0.25, quiet_after_ready=False):
    """Keep the accepted socket open; only the read side can establish peer close."""
    deadline = time.monotonic() + limit
    next_line = time.monotonic()
    lines = 0
    while (now := time.monotonic()) < deadline:
        if now >= next_line:
            try:
                peer.settimeout(min(interval, deadline - now))
                peer.sendall(PRE_BANNER)
            except (BrokenPipeError, ConnectionResetError):
                next_line = deadline
            else:
                lines += 1
                if lines == 2:
                    ready.set_result(None)
                next_line = deadline if quiet_after_ready and lines >= 2 else now + interval
        peer.settimeout(max(0.001, min(next_line, deadline) - time.monotonic()))
        try:
            data = peer.recv(4096)
        except socket.timeout:
            continue
        except ConnectionResetError:
            data = b""
        if not data:
            if not cancelling.is_set():
                raise RuntimeError("SSH peer saw Android close before cancellation")
            return
    raise RuntimeError("SSH peer did not observe Android close")


def require_empty_stage(app_archive):
    if list(stage_entries(app_archive())):
        raise RuntimeError("SSH stage not empty")


def check_open_close(instrument, reverse, app_archive, command, *, phase):
    with socket.create_server(("127.0.0.1", 0)) as hold, socket.create_server(("127.0.0.1", 0)) as control:
        hold.settimeout(15)
        control.settimeout(15)
        reverse(SSH_PORT, hold.getsockname()[1])
        reverse(CONTROL_PORT, control.getsockname()[1])
        with ThreadPoolExecutor(max_workers=2) as worker:
            opened = worker.submit(instrument, phase, {"command": command, "controlPort": CONTROL_PORT})
            with control.accept()[0] as link, hold.accept()[0] as peer:
                require_empty_stage(app_archive)
                ready = Future()
                cancelling = threading.Event()
                stopped = worker.submit(drip_banner, peer, ready, cancelling, quiet_after_ready=phase == "deadline")
                ready.result(timeout=5)
                if stopped.done():
                    stopped.result()
                wait = CANCEL_WAIT if phase == "cancel" else 30
                deadline = time.monotonic() + wait
                cancelling.set()
                link.settimeout(wait)
                link.sendall(b"C")
                if link.recv(1) != b"J":
                    raise RuntimeError(f"Android did not acknowledge completed {phase}")
                stopped.result(timeout=max(0, deadline - time.monotonic()))
                require_empty_stage(app_archive)
                link.sendall(b"A")
            opened.result()
    print(f"K02_{phase.upper()}_CLOSED_PEER_AND_STAGE_EMPTY_PASS", flush=True)


def check_orphan(instrument, reverse, app_archive, call, key):
    with socket.create_server(("127.0.0.1", 0)) as control:
        control.settimeout(15)
        reverse(CONTROL_PORT, control.getsockname()[1])
        with ThreadPoolExecutor(max_workers=1) as worker:
            seeded = worker.submit(instrument, "seed", {"controlPort": CONTROL_PORT}, expect_stop=True)
            with control.accept()[0] as link:
                link.settimeout(15)
                with link.makefile("rb") as status:
                    line = status.readline(32)
                    pid = line.removesuffix(b"\n")
                    if line == pid or not pid.isdigit() or int(pid) <= 1:
                        raise RuntimeError("No staging process PID received")
                    live = app_archive()
                    entries = list(stage_entries(live))
                    if len(entries) != 1 or not entries[0][1] or not (
                        entries[0][1].startswith(b"-----BEGIN ENCRYPTED PRIVATE KEY-----\n")
                        and entries[0][1].endswith(b"\n-----END ENCRYPTED PRIVATE KEY-----\n")
                    ):
                        raise RuntimeError("Expected one encrypted PEM from the staging primitive")
                    scan_key(key, live)
                    if call("shell", "pidof", PACKAGE).split() != [pid]:
                        raise RuntimeError("Encrypted lease is not in the live profile process")
                    call("shell", "am", "force-stop", PACKAGE)
                    if status.read(1) or pid in call("shell", "ps", "-A", "-o", "PID").split():
                        raise RuntimeError("Staging process survived force-stop")
                    if list(stage_entries(app_archive())) != entries:
                        raise RuntimeError("Expected the same encrypted orphan after force-stop")
            seeded.result()
    print("K02_PROBE_SEEDED_ORPHAN_SURVIVED_FORCE_STOP_PASS", flush=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("serial", help="Dedicated emulator serial on a private ADB server")
    parser.add_argument("apk")
    parser.add_argument("--production", action="store_true", help="Run the app overlay, including cancellation and orphan cleanup")
    args = parser.parse_args()
    if os.environ.get("ANDROID_ADB_SERVER_PORT") != "22568" or args.serial != "emulator-22570":
        parser.error("Use the private emulator wrapper on ports 22568 and 22570")
    if os.environ.get("ADB_SERVER_SOCKET") != "tcp:127.0.0.1:22568":
        parser.error("Use the private loopback ADB server")
    require_owned_adb(parser)
    adb = [str(Path(os.environ["ANDROID_HOME"]) / "platform-tools" / "adb"), "-s", args.serial]

    def call(*command, check=True):
        return subprocess.run([*adb, *command], stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, check=check, timeout=90).stdout

    def reverse(device_port, host_port):
        call("reverse", f"tcp:{device_port}", f"tcp:{host_port}")

    def app_archive():
        return call("exec-out", "run-as", PACKAGE, "tar", "-c", ".")

    print("Android API", call("shell", "getprop", "ro.build.version.sdk").decode().strip(), flush=True)
    fixture = subprocess.Popen([sys.executable, str(HERE.parent.parent / "a02" / "fixture.py")],
                               stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    server = None
    key = None
    profile_id = str(uuid.uuid4())
    def fixture_event():
        deadline = time.monotonic() + 60
        line = bytearray()
        with selectors.DefaultSelector() as selector:
            selector.register(fixture.stdout, selectors.EVENT_READ)
            while not line.endswith(b"\n"):
                if not selector.select(timeout=max(0, deadline - time.monotonic())):
                    raise RuntimeError("Fixture event timed out")
                byte = os.read(fixture.stdout.fileno(), 1)
                if not byte:
                    raise RuntimeError("Fixture exited before emitting an event")
                line.extend(byte)
                if len(line) > 65536:
                    raise RuntimeError("Fixture event too large")
        return json.loads(line)

    try:
        details = fixture_event()
        client_key = Path(details["clientKey"])
        subprocess.run(["ssh-keygen", "-p", "-m", "PKCS8", "-P", "", "-N", "", "-f", str(client_key)],
                       check=True, stdout=subprocess.DEVNULL, timeout=30)
        wrapper = Path(details["command"])
        command_log = wrapper.parent / "commands"
        wrapper.write_text(wrapper.read_text().replace(
            "#!/bin/sh\n", f"#!/bin/sh\necho invoked >> {shlex.quote(str(command_log))}\n", 1))
        key = bytearray(client_key.read_bytes())
        server = socket.socket()
        server.bind(("127.0.0.1", 0))
        server.listen(1)
        server.settimeout(45)
        reverse(SSH_PORT, details["port"])
        reverse(KEY_PORT, server.getsockname()[1])
        call("install", "-r", str(Path(args.apk).resolve()))

        def send_key():
            with server.accept()[0] as client:
                client.settimeout(10)
                client.sendall(key)

        sender = threading.Thread(target=send_key, daemon=True)
        sender.start()

        def instrument(phase, extra, *, expect_stop=False):
            command = ["shell", "am", "instrument", "-w", "-r", "-e", "phase", phase, "-e", "id", profile_id]
            for name, value in extra.items():
                command += ["-e", name, str(value)]
            output = call(*command, f"{PACKAGE}/jp.ydog.kelpi.k02.ProbeInstrumentation", check=not expect_stop).decode()
            if expect_stop:
                if "INSTRUMENTATION_RESULT: failure=" in output or "INSTRUMENTATION_CODE: -1" in output:
                    raise RuntimeError("Staging instrumentation finished instead of being force-stopped")
                return
            if f"result=K02_{phase.upper()}_PASS" not in output or "INSTRUMENTATION_CODE: -1" not in output:
                raise RuntimeError(f"{phase} failed: " + output[:1000])
            print(f"K02_{phase.upper()}_PASS", flush=True)

        instrument("save", {"port": SSH_PORT, "keyPort": KEY_PORT, "user": details["user"], "hostKey": details["hostKey"]})
        sender.join(timeout=45)
        if sender.is_alive():
            raise RuntimeError("Key sender did not finish")
        call("shell", "am", "force-stop", PACKAGE)
        try:
            instrument("trusted", {"command": details["command"], "terminal": details["terminal"]})
        except RuntimeError:
            ssh_log = (Path(details["clientKey"]).parent / "sshd.log").read_text()
            print("fixture accepted public key:", "Accepted publickey" in ssh_log, flush=True)
            raise
        if args.production:
            require_empty_stage(app_archive)
        call("shell", "am", "force-stop", PACKAGE)
        fixture.send_signal(signal.SIGUSR1)
        event = fixture_event()
        if event.get("event") != "hostKeyRotated":
            raise RuntimeError("Host key rotation failed")
        before = command_log.read_bytes()
        if not before:
            raise RuntimeError("Trusted command was not executed")
        instrument("changed", {"command": details["command"], "changedHostKey": details["changedHostKey"]})
        if command_log.read_bytes() != before:
            raise RuntimeError("Changed host executed a command")
        print("K02_NO_ADDITIONAL_COMMANDS_PASS", flush=True)

        if args.production:
            require_empty_stage(app_archive)
            call("shell", "am", "force-stop", PACKAGE)
            check_open_close(instrument, reverse, app_archive, details["command"], phase="cancel")
            check_open_close(instrument, reverse, app_archive, details["command"], phase="deadline")
            call("shell", "am", "force-stop", PACKAGE)
            check_orphan(instrument, reverse, app_archive, call, key)
            reverse(SSH_PORT, details["port"])
            instrument("sweep", {"command": details["command"]})
            require_empty_stage(app_archive)
            if command_log.read_bytes() != before:
                raise RuntimeError("Production continuation executed an unexpected fixture command")
            print("K02_RESTART_REMOVED_PROBE_SEEDED_ORPHAN_PASS", flush=True)

        scan_key(key, call("logcat", "-d"), app_archive())
        print("K02_LOG_AND_APP_DATA_SCAN_PASS", flush=True)
    finally:
        if key is not None:
            key[:] = b"\0" * len(key)
        if server:
            server.close()
        for port in ((SSH_PORT, KEY_PORT, CONTROL_PORT) if args.production else (SSH_PORT, KEY_PORT)):
            try:
                subprocess.run([*adb, "reverse", "--remove", f"tcp:{port}"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=10)
            except subprocess.TimeoutExpired:
                pass
        try:
            subprocess.run([*adb, "uninstall", PACKAGE], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=10)
        except subprocess.TimeoutExpired:
            pass
        fixture.terminate()
        try:
            fixture.wait(timeout=30)
        except subprocess.TimeoutExpired:
            fixture.kill()
            fixture.wait()


if __name__ == "__main__":
    main()
