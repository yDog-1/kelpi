"""Hold one naturally issued Alpha terminal.get without blocking other frames."""
import json
from threading import Thread
import time

HOLD_NS = 4_100_000_000


def publish(path, data):
    staging = path.with_suffix('.tmp')
    staging.write_text(json.dumps(data))
    staging.replace(path)


def terminal_identity(result):
    return dict(address=result['address'], rootPid=result['pid'], foregroundPid=result['foreground']['pid'])


class Gate:
    def __init__(self, root, deliver, witness):
        self.root = root
        self.deliver = deliver
        self.witness = witness

    def candidate(self, method, terminal):
        if method != 'terminal.get' or not (self.root / 'get-armed').is_file():
            return None
        expected = json.loads((self.root / 'get-armed').read_text())
        if terminal != expected['address'] or (self.root / 'get-held').exists():
            return None
        return expected, time.monotonic_ns()

    def hold(self, token, request, record, result):
        if (self.root / 'get-held').exists() or result is None:
            return False
        expected, started = token
        identity = terminal_identity(result)
        if result['state'] != 'live' or identity != expected:
            return False
        evidence = dict(request=request, epoch_ns=time.time_ns(), **identity)
        self.witness('get-held', request=request, identity=identity)
        publish(self.root / 'get-held', evidence)
        Thread(target=self.finish, args=(started, evidence, record), daemon=True).start()
        return True

    def finish(self, started, evidence, record):
        while time.monotonic_ns() - started < HOLD_NS:
            if (self.root / 'get-release').is_file():
                error = dict(jsonrpc='2.0', id=evidence['request'],
                             error=dict(code=-32603, message='Kelpi replay: one Alpha terminal.get unavailable'))
                self.deliver((record[0], record[1], json.dumps(error).encode()))
                self.witness('get-injected', request=evidence['request'])
                publish(self.root / 'get-injected', dict(evidence, injected_epoch_ns=time.time_ns()))
                return
            time.sleep(.01)
        self.deliver(record)
        self.witness('get-hold-expired', request=evidence['request'])
        (self.root / 'get-expired').touch()


def wait_for(check, seconds, description):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if result := check():
            return result
        time.sleep(.025)
    raise RuntimeError(f'timed out: {description}')


def recovered(root):
    held = json.loads((root / 'get-injected').read_text())
    rows = [json.loads(line) for line in (root / 'core.jsonl').read_text().splitlines(keepends=True) if line.endswith('\n')]
    assert len({r['connection'] for r in rows}) == 1, 'Android Core connection changed'
    injected = [r for r in rows if r['kind'] == 'get-injected']
    assert [r['request'] for r in injected] == [held['request']], 'not exactly one injected get'
    assert all(r['outcome'] == 'core-success' for r in rows if r['kind'] == 'reply'), 'unexpected Core reply failure'
    tail = rows[rows.index(injected[0]) + 1:]
    replies = [r for r in tail if r['kind'] == 'reply']
    same_alpha = [r['request'] for r in replies if r['method'] == 'terminal.get'
                  and any(t['address'] == held['address'] and t['state'] == 'live' and t['pid'] == held['rootPid']
                          and t['foreground'] == held['foregroundPid'] for t in r['terminals'])]
    lists = [r['request'] for r in replies if r['method'] == 'terminal.list'
             and any(t['address'] == held['address'] and t['state'] == 'live' for t in r['terminals'])]
    if len(same_alpha) >= 2 and lists:
        return dict(injected=held['request'], later_gets=same_alpha, later_lists=lists,
                    connection=injected[0]['connection'])


def run(fixture, action):
    root = fixture.ROOT
    if action == 'status-get-arm':
        alpha = fixture.alpha_entry()
        expected = dict(address=alpha['terminal'], rootPid=alpha['rootPid'], foregroundPid=alpha['pid'])
        if (root / 'get-armed').exists():
            raise RuntimeError('get already armed')
        publish(root / 'get-armed', expected)
        print(wait_for(lambda: (root / 'get-held').is_file() and (root / 'get-held').read_text(), 25,
                       'eligible background Alpha get'), flush=True)
    elif action == 'status-get-release':
        (root / 'get-release').touch(exist_ok=False)
        print(wait_for(lambda: (root / 'get-injected').is_file() and (root / 'get-injected').read_text(), 1,
                       'injected get within hold budget'), flush=True)
    elif action == 'status-get-recovered':
        print('One-shot Core recovery:', json.dumps(wait_for(lambda: recovered(root), 30, 'genuine Alpha and list replies')))
