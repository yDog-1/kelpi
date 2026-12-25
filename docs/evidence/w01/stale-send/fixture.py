import json
import os
import signal
import select
import subprocess
import sys
import time
import traceback
import uuid
from pathlib import Path

ROOT = Path.home() / '.w01-stale-send'
STATE = ROOT / 'state.json'
os.environ.update(DISPLAY=':99', HERDR_APP_HOME=str(ROOT / 'desktop'),
                  HERDR_APP_NO_UPDATE='1', HERDR_TELEMETRY='0', DO_NOT_TRACK='1',
                  LIBGL_ALWAYS_SOFTWARE='1')


def run(*args):
    return subprocess.run(args, check=True, text=True, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, timeout=20).stdout


def rpc(method, params):
    with subprocess.Popen(['hc', 'connect'], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL) as process:
        try:
            process.stdin.write((json.dumps(dict(jsonrpc='2.0', id=1, method=method, params=params)) + '\n').encode())
            process.stdin.flush()
            if not select.select([process.stdout], [], [], 5)[0]:
                raise TimeoutError('hc connect did not respond')
            result = json.loads(process.stdout.readline())
        finally:
            process.terminate()
    if 'error' in result:
        raise RuntimeError(result['error'])
    return result['result']


def wait(fn, description):
    deadline = time.monotonic() + 30
    while time.monotonic() < deadline:
        try:
            value = fn()
            if value:
                return value
        except (OSError, subprocess.SubprocessError, ValueError, KeyError):
            pass
        time.sleep(.1)
    raise RuntimeError('timed out: ' + description)


def spawn(name, *cmd):
    with (ROOT / (name + '.log')).open('ab') as log:
        p = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=log, stderr=log,
                             start_new_session=True)
    (ROOT / (name + '.pid')).write_text(json.dumps({'pid': p.pid, 'startTicks': ticks(p.pid)}))


def ticks(pid):
    return Path(f'/proc/{pid}/stat').read_text().rsplit(')', 1)[1].split()[19]


def terminal(address):
    return rpc('terminal.get', {'terminal': address})


def members(space, document=None):
    if document is None:
        document = rpc('doc.get', {'name': 'herdr-app'})
    spaces = document['value']['spaces']
    if not isinstance(spaces, list):
        raise RuntimeError('Invalid spaces')
    original, = [s for s in spaces if s['id'] == space]
    tabs = original['tabs']
    if not isinstance(tabs, list) or not tabs:
        raise RuntimeError('Expected the fixture shell tab to remain')
    def leaves(pane):
        if pane['type'] == 'block':
            address = pane['content']['terminal']
            if not isinstance(address, str) or not address:
                raise RuntimeError('Invalid terminal pane')
            yield address
            return
        if pane['type'] not in ('row', 'column'):
            raise RuntimeError('Unknown pane type')
        children = pane['children']
        if not isinstance(children, list) or not children:
            raise RuntimeError('Invalid pane group')
        for child in children:
            yield from leaves(child)

    return [address for tab in tabs for address in leaves(tab['root'])]


def start():
    ROOT.mkdir(mode=0o700)
    (ROOT / 'requests.jsonl').touch(mode=0o600)
    run('hc', 'server', 'start')
    spawn('xvfb', 'Xvfb', ':99', '-screen', '0', '1280x800x24', '-nolisten', 'tcp', '-ac')
    wait(lambda: Path('/tmp/.X11-unix/X99').exists(), 'Xvfb')
    spawn('desktop', 'herdr-app')
    wait(lambda: run('herdr-app', 'status') or True, 'Herdr App')
    spawn('model', sys.executable, str(Path(os.environ['STALE_FIXTURE']) / 'model.py'), str(ROOT))
    port = wait(lambda: (ROOT / 'model-port').read_text().strip(), 'model')
    spaces = []
    for name in ('Alpha',):
        cwd = ROOT / name
        agent = cwd / 'agent'
        agent.mkdir(parents=True)
        (agent / 'models.json').write_text(json.dumps({'providers': {'loopback': {
            'baseUrl': f'http://127.0.0.1:{port}/v1', 'api': 'openai-completions',
            'apiKey': 'synthetic', 'models': [{'id': 'fixture'}]}}}))
        history = cwd / 'session.jsonl'
        history.write_text(json.dumps({'type': 'session', 'version': 3, 'id': str(uuid.uuid4()),
                                       'timestamp': '2024-01-01T00:00:00.000Z', 'cwd': str(cwd)}) + '\n')
        space = json.loads(run('herdr-app', 'do', 'space.new', '--name', 'W01-' + name,
                               '--folder', str(cwd), '--argv', '["/bin/sh"]'))['space']
        run('hc', 'run', '--bg', '--no-parent', '--name', 'w01-' + name.lower(),
            '--cwd', str(cwd), '--label', 'herdr.space=' + space,
            'env', 'PI_CODING_AGENT_DIR=' + str(agent), 'pi', '--offline', '--no-extensions',
            '--provider', 'loopback', '--model', 'fixture', '--session', str(history),
            '-e', os.environ['STALE_BRIDGE'])
        def find():
            terminals = rpc('terminal.list', {})['terminals']
            return next((t for t in terminals if t.get('name') == 'w01-' + name.lower() and t.get('state') == 'live'), None)
        t = wait(find, 'live Pi terminal')
        address, pid = t['address'], t['pid']
        start_ticks = ticks(pid)
        def adopted():
            document = rpc('doc.get', {'name': 'herdr-app'})
            return document and document['value'] is not None and address in members(space, document)

        wait(adopted, 'desktop adoption')
        wait(lambda: (Path.home() / '.kelpi-pi' / f'{pid}.sock').is_socket(), 'Pi bridge')
        spaces.append(dict(name=name, space=space, terminal=address, pid=pid, startTicks=start_ticks,
                           sessionFile=str(history)))
    STATE.write_text(json.dumps(spaces))
    print(json.dumps(spaces), flush=True)


def reconnect():
    import shlex

    command = os.environ['SSH_ORIGINAL_COMMAND']
    if shlex.split(command) == ['hc', 'connect']:
        pending = ROOT / 'connection.tmp'
        pending.write_text(os.environ['SSH_CONNECTION'])
        pending.replace(ROOT / 'connection')
        os.execlp('hc', 'hc', 'connect')
    os.execlp('bash', 'bash', '-c', command)


def completed(prompt):
    entry, = json.loads(STATE.read_text())

    def stopped():
        last = Path(entry['sessionFile']).read_text().splitlines()[-1]
        message = json.loads(last).get('message', {})
        if message.get('role') == 'assistant' and message.get('stopReason') == 'stop':
            text = ''.join(c['text'] for c in message['content'] if c['type'] == 'text')
            return text == 'W01 reply ' + prompt

    wait(stopped, 'completed assistant transcript')
    verify(prompt, 1)
    print('Pi assistant stop: W01 reply', prompt, 'terminal', entry['terminal'],
          'pid', entry['pid'], 'startTicks', entry['startTicks'])


def android():
    import shlex
    import threading
    from s04 import read_frame, frame

    command = os.environ['SSH_ORIGINAL_COMMAND']
    if shlex.split(command) != ['hc', 'connect']:
        os.execlp('bash', 'bash', '-c', command)
    core = subprocess.Popen(['hc', 'connect'], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    pending = {}
    lock = threading.Lock()
    trace = (ROOT / 'gate.log').open('a', buffering=1)

    def deliver(data):
        with lock:
            sys.stdout.buffer.write(data)
            sys.stdout.buffer.flush()

    def delayed(data):
        for _ in range(600):
            if (ROOT / 'release').exists():
                break
            time.sleep(.1)
        deliver(data)
        print('released', file=trace)
        (ROOT / 'released').touch()

    def requests():
        try:
            core.stdin.write(sys.stdin.buffer.readline())
            core.stdin.flush()
            while record := read_frame(sys.stdin.buffer):
                channel, kind, body = record
                if channel == kind == 0:
                    msg = json.loads(body)
                    if 'id' in msg:
                        pending[msg['id']] = msg['method']
                core.stdin.write(frame(*record))
                core.stdin.flush()
        finally:
            core.stdin.close()

    threading.Thread(target=requests, daemon=True).start()
    deliver(core.stdout.readline())
    while record := read_frame(core.stdout):
        channel, kind, body = record
        if channel == kind == 0:
            msg = json.loads(body)
            method = pending.pop(msg.get('id'), None)
            if method == 'terminal.list' and (ROOT / 'arm').exists() and 'result' in msg:
                print('held', msg['id'], method, file=trace)
                (ROOT / 'arm').rename(ROOT / 'held')
                threading.Thread(target=delayed, args=(frame(*record),), daemon=True).start()
                continue
            if method and (ROOT / 'held').exists():
                if method == 'doc.get' and 'result' in msg:
                    deliver(frame(*record))
                    entry, = json.loads(STATE.read_text())
                    try:
                        absent = entry['terminal'] not in members(entry['space'], msg['result'])
                    except (KeyError, TypeError, ValueError, RuntimeError):
                        absent = False
                    print('parked' if absent else 'invalid', msg['id'], method, file=trace)
                    continue
                print('ok' if 'result' in msg else 'error', msg['id'], method, file=trace)
        deliver(frame(*record))


def park(address, pid):
    entries = json.loads(STATE.read_text())
    entry = next((e for e in entries if e['terminal'] == address and e['pid'] == pid), None)
    if entry is None:
        raise RuntimeError('address and PID do not identify a fixture terminal')
    def same():
        info = terminal(address)
        return info['state'] == 'live' and info['pid'] == pid and ticks(pid) == entry['startTicks']
    if address not in members(entry['space']) or not same():
        raise RuntimeError('terminal not a live member with the original PID')
    (ROOT / 'arm').touch(exist_ok=False)
    wait((ROOT / 'held').exists, 'Android background list reply')
    print('Held genuine Android background terminal.list reply', flush=True)
    run('herdr-app', 'do', 'terminal.park', '--terminal', address)
    def parked():
        absent = address not in members(entry['space'])
        return absent and same()
    wait(parked, 'parked membership and original live Pi')
    print('READY_TO_TAP', flush=True)


def inspect():
    entries = json.loads(STATE.read_text())
    print(json.dumps({'spaces': entries, 'document': rpc('doc.get', {'name': 'herdr-app'}),
                      'terminals': rpc('terminal.list', {}),
                      'requests': [json.loads(line) for line in (ROOT / 'requests.jsonl').read_text().splitlines()]}))


def verify(prompt, expected):
    if expected < 0:
        raise ValueError('expected count must be nonnegative')
    if not prompt:
        raise ValueError('prompt must not be empty')
    records = [json.loads(line) for line in (ROOT / 'requests.jsonl').read_text().splitlines()]
    def count(value):
        if isinstance(value, str):
            return value.count(prompt)
        if isinstance(value, list):
            return sum(count(v) for v in value)
        if isinstance(value, dict):
            return sum(count(v) for v in value.values())
        return 0
    counts = [count(r['user_messages']) for r in records]
    occurrences = sum(counts)
    matching_requests = sum(c > 0 for c in counts)
    transcript_messages = 0
    transcript_summary = []
    for entry in json.loads(STATE.read_text()):
        info = terminal(entry['terminal'])
        if info['state'] != 'live' or info['pid'] != entry['pid'] or ticks(entry['pid']) != entry['startTicks']:
            raise RuntimeError('fixture Pi identity changed: ' + entry['terminal'])
        with open(entry['sessionFile']) as transcript:
            for line in transcript:
                item = json.loads(line)
                message = item.get('message', {})
                transcript_summary.append({'type': item.get('type'), 'role': message.get('role'),
                                           'customType': item.get('customType'),
                                           'content': item.get('content', message.get('content'))})
                if item.get('type') == 'custom_message' and item.get('customType') == 'kelpi-s02-prompt':
                    transcript_messages += count(item.get('content')) > 0
    print(json.dumps({'requests': len(records), 'matchingRequests': matching_requests,
                      'occurrences': occurrences, 'transcriptMessages': transcript_messages}))
    expected_total = 1 + (expected if prompt.startswith('w01stale') else 0)
    if len(records) != expected_total or occurrences != expected or matching_requests != expected or transcript_messages != expected:
        print(json.dumps({'transcript': transcript_summary}))
        raise SystemExit(1)


def stop():
    try:
        run('herdr-app', 'do', 'app.quit')
    except subprocess.SubprocessError:
        pass
    try:
        run('hc', 'server', 'stop')
    except subprocess.SubprocessError:
        pass
    for name in ('model', 'desktop', 'xvfb'):
        try:
            process = json.loads((ROOT / (name + '.pid')).read_text())
            if ticks(process['pid']) == process['startTicks']:
                os.kill(process['pid'], signal.SIGTERM)
        except (OSError, ValueError, KeyError):
            pass
    print('STOPPED')


if __name__ == '__main__':
    try:
        command, *args = sys.argv[1:]
        if command == 'android' and not args:
            android()
        elif command == 'reconnect' and not args:
            reconnect()
        elif command == 'completed' and len(args) == 1:
            completed(args[0])
        elif command == 'start' and not args:
            start()
        elif command == 'park' and len(args) == 2:
            park(args[0], int(args[1]))
        elif command == 'inspect' and not args:
            inspect()
        elif command == 'requests' and not args:
            sys.stdout.write((ROOT / 'requests.jsonl').read_text())
        elif command == 'verify' and len(args) == 2:
            verify(args[0], int(args[1]))
        elif command == 'stop' and not args:
            stop()
        else:
            raise ValueError('usage: stale-send start|inspect|requests|stop|park ADDRESS PID|verify PROMPT EXPECTED')
    except Exception as exc:
        print(f'stale-send: {exc}', file=sys.stderr)
        traceback.print_exc()
        sys.exit(1)
