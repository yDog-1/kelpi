import json
import os
import re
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


def start(images=False):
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
    for name in ('Alpha', 'Beta', 'Plain', 'Wrong', 'Lost', 'Slow') if images else ('Alpha',):
        cwd = ROOT / name
        agent = cwd / 'agent'
        agent.mkdir(parents=True)
        model = {'id': name.lower(), 'input': ['text', 'image']} if images else {'id': 'fixture'}
        (agent / 'models.json').write_text(json.dumps({'providers': {'loopback': {
            'baseUrl': f'http://127.0.0.1:{port}/v1', 'api': 'openai-completions',
            'apiKey': 'synthetic', 'models': [model]}}}))
        extra = []
        if images:
            (agent / 'settings.json').write_text(json.dumps({'retry': {'enabled': False}, 'compaction': {'enabled': False}}))
            extra = ['KELPI_IMAGE_REPLAY=' + name, 'KELPI_IMAGE_AUDIT=' + str(ROOT / 'images.log')]
            if name != 'Plain':
                extra.append('KELPI_PI_IMAGE_INPUT=image-prompt-v1')
        history = cwd / 'session.jsonl'
        history.write_text(json.dumps({'type': 'session', 'version': 3, 'id': str(uuid.uuid4()),
                                       'timestamp': '2024-01-01T00:00:00.000Z', 'cwd': str(cwd)}) + '\n')
        space = json.loads(run('herdr-app', 'do', 'space.new', '--name', 'W01-' + name,
                               '--folder', str(cwd), '--argv', '["/bin/sh"]'))['space']
        run('hc', 'run', '--bg', '--no-parent', '--name', 'w01-' + name.lower(),
            '--cwd', str(cwd), '--label', 'herdr.space=' + space,
            'env', 'PI_CODING_AGENT_DIR=' + str(agent), *extra, 'pi', '--offline', '--no-extensions',
            *(['--no-tools'] if images else []),
            '--provider', 'loopback', '--model', model['id'], '--session', str(history),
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
        with history.open() as transcript:
            session_id = json.loads(transcript.readline())['id']
        spaces.append(dict(name=name, space=space, terminal=address, pid=pid, startTicks=start_ticks,
                           sessionFile=str(history), sessionId=session_id))
    if images:
        (ROOT / 'images.log').touch()
        capture = ROOT / 'raw'
        capture.mkdir()
        (capture / 'bracketed-paste').touch()
        run('hc', 'run', '--bg', '--no-parent', '--name', 'image-replay-raw-pty',
            sys.executable, str(Path(os.environ['STALE_FIXTURE']) / 'paste.py'), str(capture))
        raw = next(t['address'] for t in rpc('terminal.list', {})['terminals'] if t['name'] == 'image-replay-raw-pty')
        spaces.append(dict(name='Raw', terminal=raw))
    STATE.write_text(json.dumps(spaces))
    print(json.dumps(spaces), flush=True)


def reconnect():
    import shlex

    command = os.environ['SSH_ORIGINAL_COMMAND']
    if shlex.split(command) == ['hc', 'connect']:
        pending = ROOT / 'connection.tmp'
        pending.write_text(os.environ['SSH_CONNECTION'])
        pending.replace(ROOT / 'connection')
        pending = ROOT / 'core-client.tmp'
        pending.write_text(json.dumps({'pid': os.getpid(), 'startTicks': ticks(os.getpid())}))
        pending.replace(ROOT / 'core-client')
        os.execlp('hc', 'hc', 'connect')
    os.execlp('bash', 'bash', '-c', command)


def completed(prompt):
    entry, = json.loads(STATE.read_text())

    def stopped():
        lines = Path(entry['sessionFile']).read_text().splitlines()
        if json.loads(lines[0])['id'] != entry['sessionId']:
            raise RuntimeError('fixture Pi journal session ID changed')
        message = json.loads(lines[-1]).get('message', {})
        if message.get('role') == 'assistant' and message.get('stopReason') == 'stop':
            text = ''.join(c['text'] for c in message['content'] if c['type'] == 'text')
            return text == 'W01 reply ' + prompt

    wait(stopped, 'completed assistant transcript')
    verify(prompt, 1)
    print('Pi assistant stop: W01 reply', prompt, 'terminal', entry['terminal'],
          'pid', entry['pid'], 'startTicks', entry['startTicks'], 'session ID unchanged')


def tap_request_method(msg, entry):
    method, params = msg.get('method'), msg.get('params')
    if ((method == 'terminal.get' and params == {'terminal': entry['terminal']}) or
            (method == 'doc.get' and params == {'name': 'herdr-app'})):
        return method
    return None


def tap_result_valid(method, msg, entry):
    try:
        result = msg['result']
        if method == 'terminal.get':
            return (result['address'] == entry['terminal'] and result['state'] == 'live'
                    and result['pid'] == entry['pid'] and ticks(entry['pid']) == entry['startTicks'])
        if method == 'doc.get':
            return (type(result['version']) is int and result['version'] >= 0
                    and entry['terminal'] not in members(entry['space'], result))
    except (OSError, ValueError, KeyError, TypeError, RuntimeError):
        pass
    return False


class SubscriptionGate:
    def __init__(self, root, send, encode, trace, is_parked):
        self.root, self.send, self.encode = root, send, encode
        self.trace, self.is_parked = trace, is_parked
        self.channels = set()
        self.partial = {}
        self.held_channel = None
        self.queue = []
        self.held_partial = b''
        import threading
        self.lock = threading.Lock()

    def subscribed(self, msg):
        result = msg.get('result')
        if isinstance(result, dict) and type(result.get('channel')) is int and result['channel'] > 0:
            self.channels.add(result['channel'])

    def observe_held(self, body):
        lines = (self.held_partial + body).split(b'\n')
        self.held_partial = lines.pop()
        for line in lines:
            self.check_missed(line)

    def check_missed(self, line):
        try:
            message = json.loads(line)
            if message.get('method') == 'missed' and ((self.root / 'arm').exists() or self.held_channel is not None):
                print('invalid missed', line.decode('utf-8', 'replace'), file=self.trace)
                (self.root / 'invalid').touch()
        except (ValueError, AttributeError, TypeError):
            pass

    def record(self, record):
        channel, kind, body = record
        with self.lock:
            if channel == self.held_channel:
                self.queue.append(record)
                if kind == 0:
                    self.observe_held(body)
                if kind == 2:
                    print('invalid subscription-close', channel, file=self.trace)
                    (self.root / 'invalid').touch()
                return
            if channel not in self.channels or kind != 0:
                if kind == 2 and channel in self.channels:
                    if self.partial.get(channel):
                        self.send(self.encode(channel, 0, self.partial[channel]))
                    self.partial.pop(channel, None)
                    self.channels.discard(channel)
                    if (self.root / 'arm').exists():
                        print('invalid subscription-close', channel, file=self.trace)
                        (self.root / 'invalid').touch()
                self.send(self.encode(*record))
                return
            data = self.partial.pop(channel, b'') + body
            lines = data.split(b'\n')
            self.partial[channel] = lines.pop()
            for index, line in enumerate(lines):
                self.check_missed(line)
                try:
                    event = json.loads(line)
                    params = event.get('params', {})
                    data = params.get('data', {})
                    version = data.get('version')
                    match = (event.get('method') == 'event' and params.get('type') == 'doc'
                             and params.get('machine') is None
                             and data.get('name') == 'herdr-app' and type(version) is int)
                except (ValueError, AttributeError, TypeError):
                    match = False
                versions = self.is_parked() if match and (self.root / 'arm').exists() and not (self.root / 'invalid').exists() else None
                if versions is not None and version == versions[1] and versions[1] > versions[0]:
                    self.held_channel = channel
                    rest = b'\n'.join(lines[index:]) + b'\n' + self.partial.pop(channel)
                    self.queue.append((channel, kind, rest))
                    self.observe_held(rest)
                    print('held', channel, 'event', line.decode('utf-8', 'replace'),
                          'pre-park-version', versions[0], 'observed-version', versions[1], file=self.trace)
                    (self.root / 'arm').rename(self.root / 'held')
                    return
                self.send(self.encode(channel, kind, line + b'\n'))

    def release(self):
        with self.lock:
            if self.held_channel is None or (self.root / 'invalid').exists():
                return False
            trailing = len(self.held_partial)
            records = list(self.queue)
            for i in range(len(records) - 1, -1, -1):
                channel, kind, body = records[i]
                if not trailing:
                    break
                if kind != 0:
                    continue
                count = min(trailing, len(body))
                records[i] = (channel, kind, body[:len(body) - count])
                trailing -= count
            self.partial[self.held_channel] = self.held_partial
            for channel, kind, body in records:
                if kind != 0 or body:
                    self.send(self.encode(channel, kind, body))
            self.queue.clear()
            self.held_channel = None
            self.held_partial = b''
            print('released', file=self.trace)
            (self.root / 'released').touch()
            return True


def android():
    import shlex
    import threading
    from s04 import read_frame, frame

    command = os.environ['SSH_ORIGINAL_COMMAND']
    if shlex.split(command) != ['hc', 'connect']:
        os.execlp('bash', 'bash', '-c', command)
    core = subprocess.Popen(['hc', 'connect'], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    pending = {}
    tap_requests = {}
    lock = threading.Lock()
    trace = (ROOT / 'gate.log').open('a', buffering=1)
    subscription_mode = (ROOT / 'subscription-mode').exists()

    def deliver(data):
        with lock:
            sys.stdout.buffer.write(data)
            sys.stdout.buffer.flush()

    def is_parked():
        try:
            entry, = json.loads(STATE.read_text())
            baseline = json.loads((ROOT / 'pre-park-version').read_text())
            document = rpc('doc.get', {'name': 'herdr-app'})
            version = document['version']
            if (type(baseline) is int and type(version) is int and
                    entry['terminal'] not in members(entry['space'], document)):
                return baseline, version
        except (OSError, ValueError, KeyError, TypeError, RuntimeError, subprocess.SubprocessError):
            pass
        return None

    gate = SubscriptionGate(ROOT, deliver, frame, trace, is_parked)

    def release_subscription():
        while not (ROOT / 'release').exists():
            time.sleep(.1)
        gate.release()

    if subscription_mode:
        threading.Thread(target=release_subscription, daemon=True).start()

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
                        if subscription_mode and (ROOT / 'tap-arm').exists():
                            entry, = json.loads(STATE.read_text())
                            method = tap_request_method(msg, entry)
                            if method:
                                tap_requests[msg['id']] = method
                                print('tap-request', msg['id'], method, file=trace)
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
            tap_method = tap_requests.pop(msg.get('id'), None)
            if tap_method:
                entry, = json.loads(STATE.read_text())
                valid = tap_result_valid(tap_method, msg, entry)
                print('tap-ok' if valid else 'tap-invalid', msg['id'], tap_method, file=trace)
                if valid and tap_method == 'terminal.get':
                    address, pid, start = entry['terminal'], entry['pid'], entry['startTicks']
                    if not (re.fullmatch(r't\d+[a-z]*', address) and type(pid) is int and pid > 0
                            and isinstance(start, str) and start.isascii() and start.isdigit()):
                        raise RuntimeError('Invalid identity for tap trace')
                    print('tap-identity', address, pid, start, file=trace)
                if valid and tap_method == 'doc.get':
                    print('tap-doc-version', msg['result']['version'], file=trace)
                if tap_method == 'doc.get':
                    print('parked' if valid else 'invalid', msg['id'], tap_method, file=trace)
                deliver(frame(*record))
                continue
            if subscription_mode and method == 'events.subscribe':
                gate.subscribed(msg)
            if not subscription_mode and method == 'terminal.list' and (ROOT / 'arm').exists() and 'result' in msg:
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
        if subscription_mode:
            gate.record(record)
        else:
            deliver(frame(*record))


def park(address, pid):
    entries = json.loads(STATE.read_text())
    entry = next((e for e in entries if e['terminal'] == address and e['pid'] == pid), None)
    if entry is None:
        raise RuntimeError('address and PID do not identify a fixture terminal')
    def same():
        info = terminal(address)
        return info['state'] == 'live' and info['pid'] == pid and ticks(pid) == entry['startTicks']
    document = rpc('doc.get', {'name': 'herdr-app'})
    if address not in members(entry['space'], document) or not same():
        raise RuntimeError('terminal not a live member with the original PID')
    if (ROOT / 'subscription-mode').exists():
        version = document['version']
        if type(version) is not int:
            raise RuntimeError('invalid pre-park document version')
        (ROOT / 'pre-park-version').write_text(json.dumps(version))
    (ROOT / 'arm').touch(exist_ok=False)
    if (ROOT / 'subscription-mode').exists():
        run('herdr-app', 'do', 'terminal.park', '--terminal', address)
        def held():
            if (ROOT / 'invalid').exists():
                raise RuntimeError('subscription invalidated while armed')
            return (ROOT / 'held').exists()
        wait(held, 'Android membership notification')
        print('Held genuine Android membership notification', flush=True)
    else:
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
        elif command == 'image-park' and not args:
            alpha, = [entry for entry in json.loads(STATE.read_text()) if entry['name'] == 'Alpha']
            run('herdr-app', 'do', 'terminal.park', '--terminal', alpha['terminal'])
            wait(lambda: alpha['terminal'] not in members(alpha['space']), 'image replay pane removal')
        elif command == 'image-cut-after-prepare' and not args:
            wait(lambda: 'prepared Slow' in (ROOT / 'images.log').read_text().splitlines(), 'Slow image prepare')
            client = json.loads((ROOT / 'core-client').read_text())
            pid = client['pid']
            assert ticks(pid) == client['startTicks']
            assert Path(f'/proc/{pid}/cmdline').read_bytes() == b'hc\x00connect\x00'
            os.kill(pid, signal.SIGTERM)
        elif command == 'completed' and len(args) == 1:
            completed(args[0])
        elif command == 'start' and args in ([], ['image']):
            start(images=bool(args))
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
