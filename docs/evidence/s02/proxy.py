"""Loopback SSH helper with fault injection for the S02 fixture."""
import json
import socket
import sys
from pathlib import Path

root = Path(__file__).resolve().parent
mode = (root / "mode").read_text()
line = sys.stdin.buffer.readline(65537)
if not line.endswith(b"\n") or len(line) > 65536:
    raise ValueError("expected one bounded JSONL request")
request = json.loads(line)
if request.get("op") == "prompt-v4" and request.get("requestId") == "s02-probe":
    if request["version"] != 4 or request["priorToken"] is not None:
        raise ValueError("first prompt must use version 4 and a null prior token")
    (root / "submitted-token").write_text(request["token"])
fault_path = root / "status-fault"
fault = fault_path.read_text() if request.get("op") == "status" and fault_path.exists() else ""

with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as bridge:
    bridge.settimeout(30)
    bridge.connect(str(root / "bridge.sock"))
    bridge.sendall(line)
    with bridge.makefile("rb") as incoming:
        for answer in incoming:
            if request.get("op") == "prompt-v4" and mode != "complete":
                kind = json.loads(answer)["kind"]
                if mode in ("lost-ack", "mismatch") and kind == "accepted":
                    (root / "dropped-ack").touch()
                    break
            else:
                kind = None
            if fault:
                status = json.loads(answer)
                if status["kind"] != "settled":
                    raise ValueError("fault injection requires a real settled status")
                if fault == "request":
                    status["requestId"] += "-other"
                elif fault == "token":
                    status["token"] += "-other"
                elif fault == "accepted-leaf":
                    status["acceptedIdentity"]["leafId"] += "-other"
                elif fault == "pid":
                    status["settledIdentity"]["pid"] += 1
                elif fault == "start-ticks":
                    status["settledIdentity"]["startTicks"] += "1"
                elif fault == "session":
                    status["settledIdentity"]["sessionId"] += "-other"
                elif fault == "legacy":
                    for key in ("version", "token", "acceptedIdentity", "settledIdentity"):
                        del status[key]
                elif fault not in ("malformed", "duplicate-key"):
                    raise ValueError("unknown fixture fault")
                answer = (json.dumps(status, separators=(",", ":")) + "\n").encode()
                if fault == "duplicate-key":
                    answer = b'{"token":"wrong",' + answer[1:]
                if fault == "malformed":
                    answer = answer[:-2] + b"\n"
            if request.get("op") == "prompt-v4" and json.loads(answer)["kind"] == "settled":
                (root / "stream-receipt").write_bytes(answer)
            sys.stdout.buffer.write(answer)
            sys.stdout.buffer.flush()
            if fault:
                (root / f"served-{fault}").touch()
            if mode == "midstream" and kind == "delta":
                (root / "dropped-midstream").touch()
                break
