import http.client
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
from tempfile import TemporaryDirectory
import threading
import unittest
from http.server import ThreadingHTTPServer

import serve


class FixtureTest(unittest.TestCase):
    def test_model_holds_each_fragment_until_its_release(self):
        with TemporaryDirectory() as temp, ThreadingHTTPServer(("127.0.0.1", 0), serve.Model) as server:
            root = Path(temp)
            server.root, server.calls, server.call_lock = root, 0, threading.Lock()
            threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                for call in (1, 2):
                    connection = http.client.HTTPConnection("127.0.0.1", server.server_port, timeout=5)
                    connection.request("POST", "/", json.dumps({"messages": []}))
                    response = connection.getresponse()
                    self.assertIn(b"synthetic ", response.readline())
                    response.readline()
                    serve.host.wait_for(lambda: (root / f"fragment-{call}").exists(), "first fragment")
                    (root / f"release-{call}").touch()
                    self.assertIn(f"loopback response {call}".encode(), response.read())
                    connection.close()
                self.assertEqual(2, len(serve.host.json_lines(root / "model-calls")))
            finally:
                server.shutdown()

    def test_ack_drop_is_one_shot_and_preserves_extra_fields(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            listener = socket.socket(socket.AF_UNIX)
            listener.bind(str(root / "bridge.sock"))
            listener.listen()
            answer = b'{"kind":"accepted","extra":"kept"}\n'

            def bridge():
                for _ in range(2):
                    conn, _ = listener.accept()
                    with conn:
                        conn.recv(65536)
                        conn.sendall(answer)
                listener.close()

            thread = threading.Thread(target=bridge)
            thread.start()
            (root / "drop-next-ack").touch()
            env = dict(os.environ, SSH_ORIGINAL_COMMAND="'kelpi-s05-pi'")
            args = [sys.executable, "-B", str(Path(serve.__file__).resolve()), str(root), "unused"]
            request = '{"op":"prompt-v4","version":4}\n'
            first = subprocess.run(args, input=request, text=True, capture_output=True, env=env, check=True)
            second = subprocess.run(args, input=request, text=True, capture_output=True, env=env, check=True)
            thread.join(5)
            self.assertEqual("", first.stdout)
            self.assertEqual(answer.decode(), second.stdout)
            self.assertFalse((root / "drop-next-ack").exists())
            self.assertEqual(1, len(serve.host.json_lines(root / "dropped-acks")))
            self.assertEqual(4, len(serve.host.json_lines(root / "connections")))


if __name__ == "__main__":
    unittest.main()
