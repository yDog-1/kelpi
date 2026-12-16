#!/usr/bin/env python3
"""Run the K02 probe against a dedicated emulator and disposable A02 fixture."""
import argparse
import json
import os
import signal
import selectors
import shlex
import socket
import subprocess
import sys
import threading
import time
import uuid
from pathlib import Path

HERE = Path(__file__).resolve().parent
PACKAGE = "jp.ydog.kelpi.k02"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("serial", help="Dedicated emulator serial on a private ADB server")
    parser.add_argument("apk")
    args = parser.parse_args()
    if os.environ.get("ANDROID_ADB_SERVER_PORT") != "22568" or args.serial != "emulator-22570":
        parser.error("Use the private emulator wrapper on ports 22568 and 22570")
    if os.environ.get("ADB_SERVER_SOCKET") != "tcp:127.0.0.1:22568":
        parser.error("Use the private loopback ADB server")
    adb = ["adb", "-s", args.serial]

    def call(*command, input=None):
        return subprocess.run([*adb, *command], input=input, stdout=subprocess.PIPE,
                              stderr=subprocess.PIPE, check=True, timeout=90).stdout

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
        ssh_port, key_port = 42201, 42202
        call("reverse", f"tcp:{ssh_port}", f"tcp:{details['port']}")
        call("reverse", f"tcp:{key_port}", f"tcp:{server.getsockname()[1]}")
        call("install", "-r", str(Path(args.apk).resolve()))

        def send_key():
            with server.accept()[0] as client:
                client.settimeout(10)
                client.sendall(key)

        sender = threading.Thread(target=send_key, daemon=True)
        sender.start()

        def instrument(phase, extra):
            command = ["shell", "am", "instrument", "-w", "-r", "-e", "phase", phase, "-e", "id", profile_id]
            for name, value in extra.items():
                command += ["-e", name, str(value)]
            output = call(*command, f"{PACKAGE}/.ProbeInstrumentation").decode()
            if f"result=K02_{phase.upper()}_PASS" not in output or "INSTRUMENTATION_CODE: -1" not in output:
                raise RuntimeError(f"{phase} failed: " + output[:1000])
            print(f"K02_{phase.upper()}_PASS", flush=True)

        instrument("save", {"port": ssh_port, "keyPort": key_port, "user": details["user"], "hostKey": details["hostKey"]})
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
        call("shell", "am", "force-stop", PACKAGE)
        os.kill(details["pid"], signal.SIGUSR1)
        event = fixture_event()
        if event.get("event") != "hostKeyRotated":
            raise RuntimeError("Host key rotation failed")
        before = command_log.read_bytes()
        if not before:
            raise RuntimeError("Trusted command was not executed")
        instrument("changed", {"command": details["command"], "changedHostKey": details["changedHostKey"]})
        if command_log.read_bytes() != before:
            raise RuntimeError("Changed host executed a command")
        logs = call("logcat", "-d")
        app_data = call("exec-out", "run-as", PACKAGE, "tar", "-c", ".")
        marker = key.splitlines()[1]
        if key in logs or marker in logs or key in app_data or marker in app_data:
            raise RuntimeError("Synthetic private-key material found in logs or app data")
        print("K02_LOG_AND_APP_DATA_SCAN_PASS", flush=True)
    finally:
        if key is not None:
            key[:] = b"\0" * len(key)
        if server:
            server.close()
        for port in (42201, 42202):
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
