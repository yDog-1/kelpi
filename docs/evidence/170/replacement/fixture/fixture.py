import hashlib
import json
import os
import signal
import select
import shlex
import socket
import subprocess
import sys
import time
import traceback
import uuid
from pathlib import Path

ROOT = Path.home() / '.w01-inbox'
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


def start(status=False, activity=False, history_fixture=False, shared_space=False):
    ROOT.mkdir(mode=0o700)
    (ROOT / 'requests.jsonl').touch(mode=0o600)
    run('hc', 'server', 'start')
    spawn('xvfb', 'Xvfb', ':99', '-screen', '0', '1280x800x24', '-nolisten', 'tcp', '-ac')
    wait(lambda: Path('/tmp/.X11-unix/X99').exists(), 'Xvfb')
    spawn('desktop', 'herdr-app')
    wait(lambda: run('herdr-app', 'status') or True, 'Herdr App')
    model = 'status_model.py' if status else 'model.py'
    spawn('model', sys.executable, str(Path(os.environ['W01_FIXTURE']) / model), str(ROOT))
    port = wait(lambda: (ROOT / 'model-port').read_text().strip(), 'model')
    spaces = []
    for name in ('Alpha', 'Beta'):
        cwd = ROOT / name
        agent = cwd / 'agent'
        agent.mkdir(parents=True)
        (agent / 'models.json').write_text(json.dumps({'providers': {'loopback': {
            'baseUrl': f'http://127.0.0.1:{port}/v1', 'api': 'openai-completions',
            'apiKey': 'synthetic', 'models': [{'id': 'fixture'}]}}}))
        history = cwd / 'session.jsonl'
        fresh_session(history, cwd, seed=f'Retained {name} only' if history_fixture else None)
        if shared_space and spaces:
            space = spaces[0]['space']
        else:
            space = json.loads(run('herdr-app', 'do', 'space.new', '--name', 'W01-' + name,
                                   '--folder', str(cwd), '--argv', '["/bin/sh"]'))['space']
        pi_args = ['env', 'PI_CODING_AGENT_DIR=' + str(agent), 'pi', '--offline', '--no-extensions',
                   '--provider', 'loopback', '--model', 'fixture', '-e', os.environ['W01_BRIDGE']]
        if activity and name == 'Alpha':
            dialog = Path(os.environ['W01_FIXTURE']) / 'activity-dialog.ts'
            pi_args.extend(['-e', str(dialog)])
        pi_args.append('--session')
        if name == 'Alpha':
            replacement = cwd / 'replacement.jsonl'
            fresh_session(replacement, cwd)
            os.mkfifo(cwd / 'start-replacement', 0o600)
            rc = cwd / 'shell.rc'
            rc.write_text('set -m\n' + shlex.join([*pi_args, str(history)]) + '\n'
                          'read -r action < start-replacement\n'
                          'if [[ $action == start ]]; then\n'
                          '  ' + shlex.join([*pi_args, str(replacement)]) + '\nfi\n')
            command = ['bash', '--noprofile', '--rcfile', str(rc), '-i']
        else:
            command = [*pi_args, str(history)]
        run('hc', 'run', '--bg', '--no-parent', '--name', 'w01-' + name.lower(),
            '--cwd', str(cwd), '--label', 'herdr.space=' + space, *command)
        def find():
            terminals = rpc('terminal.list', {})['terminals']
            return next((t for t in terminals if t.get('name') == 'w01-' + name.lower() and t.get('state') == 'live'), None)
        t = wait(find, 'live Pi terminal')
        address = t['address']
        shell_pid = t['pid']
        shell_ticks = ticks(shell_pid)
        pid = wait(lambda: bridge_pid(address, shell_pid, name), f'{name} foreground Pi bridge')
        start_ticks = ticks(pid)
        def adopted():
            document = rpc('doc.get', {'name': 'herdr-app'})
            return document and document['value'] is not None and address in members(space, document)

        wait(adopted, 'desktop adoption')
        wait(lambda: (Path.home() / '.kelpi-pi' / f'{pid}.sock').is_socket(), 'Pi bridge')
        spaces.append(dict(name=name, space=space, terminal=address, pid=pid, startTicks=start_ticks,
                           rootPid=shell_pid, rootTicks=shell_ticks, sessionFile=str(history), historyFixture=history_fixture))
    STATE.write_text(json.dumps(spaces))
    print(json.dumps(spaces), flush=True)


def fresh_session(path, cwd, seed=None):
    timestamp = '2024-01-01T00:00:00.000Z'
    entries = [dict(type='session', version=3, id=str(uuid.uuid4()), timestamp=timestamp, cwd=str(cwd))]
    if seed is not None:
        entries.append(dict(type='message', id=uuid.uuid4().hex[:8], parentId=None, timestamp=timestamp,
                            message=dict(role='user', content=seed, timestamp=1704067200000)))
    path.write_text(''.join(json.dumps(entry) + '\n' for entry in entries))


def bridge_path(pid):
    return Path.home() / '.kelpi-pi' / f'{pid}.sock'


def bridge_pid(address, root_pid, name):
    process = terminal(address)['foreground']['pid'] if name == 'Alpha' else root_pid
    if name == 'Alpha' and process == root_pid:
        return None
    return process if bridge_path(process).is_socket() else None


def alpha_entry():
    return json.loads(STATE.read_text())[0]


def core(entry):
    t = terminal(entry['terminal'])
    assert t['address'] == entry['terminal'] and t['state'] == 'live' and t['pid'] == entry['rootPid'], t
    assert ticks(entry['rootPid']) == entry['rootTicks']
    assert entry['terminal'] in members(entry['space'])
    return t


def no_model_requests():
    model_bytes = (ROOT / 'requests.jsonl').stat().st_size
    assert model_bytes == 0, f'unexpected model request log bytes: {model_bytes}'
    return model_bytes


def exit_original():
    entry = alpha_entry()
    assert core(entry)['foreground']['pid'] == entry['pid']
    assert ticks(entry['pid']) == entry['startTicks']
    run('hc', 'keys', entry['terminal'], 'ctrl+d')
    def shell_returned():
        t = core(entry)
        return (t['foreground']['pid'] == entry['rootPid'] and
                not Path(f'/proc/{entry["pid"]}').exists() and not bridge_path(entry['pid']).exists())
    wait(shell_returned, 'Pi exited normally and foreground returned to the same shell')
    print(json.dumps(dict(action='Ctrl-D exited Pi; shell waiting', terminal=entry['terminal'],
                          rootPid=entry['rootPid'], rootTicks=entry['rootTicks'], oldPiPid=entry['pid'],
                          modelBytes=no_model_requests()), sort_keys=True))


def start_replacement():
    entry = alpha_entry()
    assert core(entry)['foreground']['pid'] == entry['rootPid']
    assert not Path(f'/proc/{entry["pid"]}').exists()
    fifo = os.open(ROOT / 'Alpha' / 'start-replacement', os.O_WRONLY | os.O_NONBLOCK)
    try:
        wrote = os.write(fifo, b'start\n')
        assert wrote == 6
    finally:
        os.close(fifo)
    wait(lambda: bridge_pid(entry['terminal'], entry['rootPid'], 'Alpha'), 'replacement foreground Pi bridge')
    snapshot(replacement=True)


def bridge_reply(pid, request):
    with socket.socket(socket.AF_UNIX) as bridge:
        bridge.settimeout(5)
        bridge.connect(str(bridge_path(pid)))
        bridge.sendall((json.dumps(request, separators=(',', ':')) + '\n').encode())
        with bridge.makefile('rb') as reply:
            return json.loads(reply.readline(397312))


def snapshot(replacement=False, status=False, after_removal=False):
    entries = json.loads(STATE.read_text())
    assert [e['name'] for e in entries] == ['Alpha', 'Beta']
    if after_removal:
        alpha, beta = entries
        assert alpha['space'] == beta['space'], 'expected both agents in one Space'
        live = {t['address'] for t in rpc('terminal.list', {})['terminals']}
        all_records = {t['address'] for t in rpc('terminal.list', {'all': True})['terminals']}
        assert alpha['terminal'] not in live and alpha['terminal'] not in all_records, 'Alpha still in Core'
        assert beta['terminal'] in live, 'Beta missing from live Core inventory'
        entries = [beta]
    rows = []
    for entry in entries:
        address = entry['terminal']
        t = core(entry)
        is_new = replacement and entry['name'] == 'Alpha'
        pid = t['foreground']['pid'] if entry['name'] == 'Alpha' else t['pid']
        if entry['name'] == 'Alpha':
            assert pid != entry['rootPid']
        start_ticks = ticks(pid)
        history = Path(entry['sessionFile'])
        if is_new:
            assert pid != entry['pid'] and start_ticks != entry['startTicks']
            assert not Path(f'/proc/{entry["pid"]}').exists()
            history = history.with_name('replacement.jsonl')
        else:
            assert (pid, start_ticks) == (entry['pid'], entry['startTicks']), entry['name']
        hello = bridge_reply(pid, {'op': 'identity', 'version': 4})
        assert hello['kind'] == 'identity' and hello['version'] == 4
        identity = hello['identity']
        if entry['historyFixture']:
            page = bridge_reply(pid, dict(op='history-v1', version=4, expected=identity, terminal=address))
            assert page['kind'] == 'history' and page['identity'] == identity and page['terminal'] == address
            messages = [row['message']['content'] for row in page['entries'] if row['type'] == 'message']
            assert messages == [f"Retained {entry['name']} only"], 'fixture did not expose its own history'
        raw = history.read_bytes()
        records = [json.loads(line) for line in raw.splitlines()]
        types = [record['type'] for record in records]
        if not status or entry['name'] == 'Beta':
            expected = ['session', 'message'] if entry['historyFixture'] else ['session', 'model_change']
            assert types == expected + ['thinking_level_change'], types
        assert (identity['pid'], identity['startTicks'], identity['sessionId']) == (
            pid, start_ticks, records[0]['id'])
        row = dict(name=entry['name'], terminal=address, space=entry['space'], rootPid=t['pid'],
                   rootTicks=entry['rootTicks'], foregroundPid=t['foreground']['pid'], pid=pid,
                   startTicks=start_ticks, sessionId=records[0]['id'],
                   sha256=hashlib.sha256(raw).hexdigest(), rowTypes=types,
                   activitySupported='activity' in hello)
        if is_new:
            original = Path(entry['sessionFile']).read_bytes()
            original_records = [json.loads(line) for line in original.splitlines()]
            assert records[0]['id'] != original_records[0]['id']
            row['originalSha256'] = hashlib.sha256(original).hexdigest()
        rows.append(row)
    for field in ('terminal', 'pid', 'sessionId'):
        assert len({row[field] for row in rows}) == len(entries), field
    result = dict(pi=rows)
    if not status:
        result['modelBytes'] = no_model_requests()
    print(json.dumps(result, sort_keys=True))


def remove_terminal():
    alpha, beta = json.loads(STATE.read_text())
    assert alpha['space'] == beta['space'] and alpha['terminal'] != beta['terminal']
    core(alpha)
    core(beta)
    assert no_model_requests() == 0
    run('hc', 'kill', alpha['terminal'])
    run('hc', 'rm', alpha['terminal'])
    print('Ended and removed the disposable Alpha Core terminal', flush=True)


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
    if len(sys.argv) >= 2 and sys.argv[1].startswith('status-'):
        import status_gate

        status_gate.main(sys.modules[__name__], *sys.argv[1:])
        raise SystemExit(0)
    actions = {'start': start, 'snapshot': snapshot, 'stop': stop, 'exit-original': exit_original,
               'start-replacement': start_replacement, 'replacement': lambda: snapshot(replacement=True),
               'metadata-start': lambda: start(activity=True),
               'removal-start': lambda: start(shared_space=True), 'remove-terminal': remove_terminal,
               'after-removal': lambda: snapshot(after_removal=True)}
    if len(sys.argv) != 2 or sys.argv[1] not in actions:
        raise SystemExit('Unsupported inbox-lease action')
    actions[sys.argv[1]]()
