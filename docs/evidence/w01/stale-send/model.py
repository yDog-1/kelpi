import json
import re
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

root = Path(sys.argv[1])
lock = threading.Lock()


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        try:
            body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
            messages = [m['content'] for m in body['messages'] if m['role'] == 'user']
        except (KeyError, TypeError, ValueError):
            messages = []
        model = body.get('model') if messages else None
        image_replay = model in ('alpha', 'beta', 'plain', 'wrong', 'lost', 'slow')
        with lock:
            with (root / 'requests.jsonl').open('a') as log:
                record = {'user_messages': messages}
                if image_replay:
                    record['model'] = model
                log.write(json.dumps(record, ensure_ascii=False) + '\n')
        matches = ['image-replay'] if image_replay else re.findall(r'w01(?:control|stale)\d+(?: directmarker)?', json.dumps(messages[-1:]))
        if len(matches) != 1:
            self.send_error(400)
            return
        token, = matches
        if not released('hold'):
            self.send_error(504)
            return
        try:
            self.send_response(200)
            self.send_header('Content-Type', 'text/event-stream')
            self.end_headers()
            def chunk(delta, reason=None):
                payload = dict(id='w01', object='chat.completion.chunk', created=1, model='fixture',
                               choices=[dict(index=0, delta=delta, finish_reason=reason)])
                self.wfile.write(f'data: {json.dumps(payload)}\n\n'.encode())
                self.wfile.flush()
            if (root / 'hold-tail').exists():
                chunk(dict(role='assistant', content='W01 reply '))
                (root / 'first-fragment').touch()
                if not released('hold-tail'):
                    return
                chunk(dict(content=token))
            else:
                chunk(dict(role='assistant', content='W01 reply ' + token))
            chunk({}, 'stop')
            self.wfile.write(b'data: [DONE]\n\n')
            self.wfile.flush()
        except (BrokenPipeError, ConnectionResetError):
            pass


def released(gate):
    deadline = time.monotonic() + 60
    while (root / gate).exists():
        if time.monotonic() >= deadline:
            return False
        time.sleep(.1)
    return True


server = ThreadingHTTPServer(('127.0.0.1', 0), Model)
(root / 'model-port').write_text(str(server.server_port))
server.serve_forever()
