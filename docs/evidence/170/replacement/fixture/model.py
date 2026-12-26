"""Record unexpected model calls without generating a response."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import sys

root = Path(sys.argv[1])


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        with (root / 'requests.jsonl').open('ab') as log:
            log.write(b'unexpected POST\n')
        self.send_error(400)


server = ThreadingHTTPServer(('127.0.0.1', 0), Model)
(root / 'model-port').write_text(str(server.server_port))
server.serve_forever()
