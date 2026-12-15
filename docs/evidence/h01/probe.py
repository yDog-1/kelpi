#!/usr/bin/env python3
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import uuid

if not __debug__:
    raise SystemExit('Run without Python optimization')
pi = '/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi'
core = shutil.which('herdr-core')
assert Path(pi).is_file() and core
assert hashlib.sha256(Path(pi).read_bytes()).hexdigest() == '55b700996ae5b4c6bc4e6f24dfe85a02326198b49d9b3b69fec1231eaeb6e6a4', 'Unexpected Pi executable'
assert subprocess.check_output([pi, '--version'], text=True).strip() == '1.10.0'
assert subprocess.check_output([core, '--version'], text=True).strip() == 'hc 0.1.23'

with tempfile.TemporaryDirectory(prefix='kelpi-h01-') as tmp:
    root = Path(tmp)
    env = {'PATH': os.environ['PATH'], 'HOME': tmp, 'XDG_RUNTIME_DIR': tmp,
           'XDG_CONFIG_HOME': tmp + '/config', 'XDG_DATA_HOME': tmp + '/data',
           'XDG_STATE_HOME': tmp + '/state', 'HC_SOCKET': tmp + '/core.sock',
           'TERM': 'xterm-256color', 'LANG': 'C.UTF-8'}
    common = ['--offline', '--agent-dir', tmp + '/agent', '--no-extensions', '--no-mcp',
              '--no-skills', '--no-prompt-templates', '--no-context-files', '--no-approve']
    live_id, ended_id = str(uuid.uuid4()), str(uuid.uuid4())
    live_path = root / 'live-root' / (live_id + '.jsonl')
    ended_path = root / 'ended-root' / (ended_id + '.jsonl')
    for path, sid, text in (
        (live_path, live_id, 'synthetic live message'),
        (ended_path, ended_id, 'synthetic ended message'),
    ):
        path.parent.mkdir()
        entries = [
            {'type': 'session', 'version': 3, 'id': sid, 'timestamp': '2024-01-01T00:00:00.000Z', 'cwd': tmp},
            {'type': 'message', 'id': 'a1b2c3d4', 'parentId': None, 'timestamp': '2024-01-01T00:00:01.000Z',
             'message': {'role': 'user', 'content': text, 'timestamp': 1704067201000}},
        ]
        path.write_text(''.join(json.dumps(e) + '\n' for e in entries))

    def hc(*args):
        return subprocess.check_output([core, *args], cwd=tmp, env=env, text=True, timeout=30)

    def read_session_in_new_rpc(path, *commands):
        request = ''.join(json.dumps({'id': command, 'type': command}) + '\n' for command in commands)
        with subprocess.Popen(
            [pi, *common, '--session', str(path), '--mode', 'rpc'],
            cwd=tmp, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
        ) as proc:
            try:
                output, _ = proc.communicate(request, timeout=15)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.communicate()
                raise
            assert proc.returncode == 0, output
            responses = {message['id']: message for line in output.splitlines()
                         if (message := json.loads(line)).get('id') in commands}
            assert set(responses) == set(commands), output
            assert all(response['success'] for response in responses.values()), responses
            return proc.pid, tuple(responses[command]['data'] for command in commands)

    try:
        ended_pid, (state,) = read_session_in_new_rpc(ended_path, 'get_state')
        assert state['sessionId'] == ended_id, state
        launch = json.loads(hc('run', '--bg', '--no-parent', '--name', 'h01', '--cwd', tmp,
                               pi, *common, '--session', str(live_path), '--name', 'h01-live'))
        terminal = launch['address']
        deadline = time.monotonic() + 15
        while True:
            info = json.loads(hc('get', terminal))
            if ((info.get('foreground') or {}).get('pid') == info['pid']
                    and (info.get('status') or {}).get('state') == 'idle'
                    and 'h01-live' in hc('read', terminal)):
                break
            assert info['state'] == 'live' and time.monotonic() < deadline, info
            time.sleep(.1)
        live_pid = info['pid']
        start = Path(f'/proc/{live_pid}/stat').read_text().rsplit(') ', 1)[1].split()[19]
        found = {}
        for directory in (live_path.parent, ended_path.parent):
            for path in directory.glob('*.jsonl'):
                entries = [json.loads(line) for line in path.read_text().splitlines()]
                found[entries[0]['id']] = (path, entries[1]['message']['content'])
        assert found == {
            live_id: (live_path, 'synthetic live message'),
            ended_id: (ended_path, 'synthetic ended message'),
        }
        hc('send', terminal, '/session')
        deadline = time.monotonic() + 15
        while live_id not in hc('read', terminal):
            assert time.monotonic() < deadline
            time.sleep(.1)
        resumed_pid, (state, messages) = read_session_in_new_rpc(ended_path, 'get_state', 'get_messages')
        assert state['sessionId'] == ended_id and Path(state['sessionFile']) == ended_path, state
        assert any(m.get('content') == 'synthetic ended message' for m in messages['messages']), messages
        assert resumed_pid not in (ended_pid, live_pid)
        assert json.loads(hc('get', terminal))['pid'] == live_pid
        assert Path(f'/proc/{live_pid}/stat').read_text().rsplit(') ', 1)[1].split()[19] == start
        print('PASS: enumerated two configured roots; read synthetic live and ended messages')
        print('PASS: live /session ID matched retained header; original PID and start ticks unchanged')
        print('PASS: ended RPC process exited; a new RPC process reopened its path, ID and message')
        print(f'live PID={live_pid}; ended PID={ended_pid}; resumed PID={resumed_pid}')
    finally:
        subprocess.run([core, 'server', 'stop'], cwd=tmp, env=env,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=20)
