import json
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

root = Path(sys.argv[1])


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        prompt = json.dumps([x['content'] for x in body['messages'] if x['role'] == 'user'])
        agent = next(key for key in ('Alpha', 'Beta') if f'HC02{key}Prompt' in prompt)
        with (root / 'requests.jsonl').open('a') as log:
            log.write(json.dumps({'agent': agent, 'prompt': json.loads(prompt)}) + '\n')
        self.send_response(200)
        self.send_header('Content-Type', 'text/event-stream')
        self.end_headers()

        def chunk(delta, reason=None):
            payload = dict(id='hc02', object='chat.completion.chunk', created=1, model='fixture',
                           choices=[dict(index=0, delta=delta, finish_reason=reason)])
            self.wfile.write(f'data: {json.dumps(payload)}\n\n'.encode())
            self.wfile.flush()

        chunk(dict(role='assistant', content=f'{agent} first fragment'))
        if agent == 'Alpha':
            deadline = time.monotonic() + 240
            next_chunk = time.monotonic() + 8
            while not (root / 'release-alpha').exists() and time.monotonic() < deadline:
                if time.monotonic() >= next_chunk:
                    chunk(dict(content='.'))
                    next_chunk += 8
                time.sleep(0.15)
        chunk(dict(content=f'; {agent} final response'))
        chunk({}, 'stop')
        self.wfile.write(b'data: [DONE]\n\n')


server = ThreadingHTTPServer(('127.0.0.1', 0), Model)
(root / 'model-port').write_text(str(server.server_port))
server.serve_forever()
