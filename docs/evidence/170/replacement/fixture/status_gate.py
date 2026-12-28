"""Inject list RPC errors only on the disposable Android Core connection."""
import json
import os
import shlex
import subprocess
import sys
import time
from threading import Lock, Thread


def witness(log, kind, **attrs):
    if log is not None:
        log.write(json.dumps(dict(epoch_ns=time.time_ns(), kind=kind, **attrs)) + '\n')


def proxy(root):
    from contextlib import ExitStack
    from s04 import frame, read_frame
    import get_once

    command = shlex.split(os.environ['SSH_ORIGINAL_COMMAND'])
    if command != ['hc', 'connect']:
        os.execlp('bash', 'bash', '-c', os.environ['SSH_ORIGINAL_COMMAND'])
    with ExitStack() as stack:
        trace = stack.enter_context((root / 'list-trace').open('a', buffering=1))
        log = stack.enter_context((root / 'core.jsonl').open('a', buffering=1)) if (root / 'witness').exists() else None
        core = stack.enter_context(subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE))
        connection = os.getpid()
        print(connection, 'open', file=trace)
        witness(log, 'open', connection=connection)
        pending = {}
        output_lock = Lock()

        def deliver(record):
            with output_lock:
                sys.stdout.buffer.write(frame(*record))
                sys.stdout.buffer.flush()

        gate = get_once.Gate(root, deliver, lambda kind, **attrs: witness(log, kind, connection=connection, **attrs))

        def forward_requests():
            try:
                core.stdin.write(sys.stdin.buffer.readline())
                core.stdin.flush()
                while record := read_frame(sys.stdin.buffer):
                    channel, kind, body = record
                    if channel == kind == 0:
                        msg = json.loads(body)
                        method = msg.get('method')
                        if method in ('terminal.list', 'terminal.get', 'events.subscribe'):
                            params = msg.get('params') or {}
                            terminal = params.get('terminal')
                            eligible = gate.candidate(method, terminal)
                            pending[msg['id']] = method, eligible
                            witness(log, 'request', connection=connection, request=msg['id'],
                                    method=method, terminal=params.get('terminal'), all=params.get('all'))
                    core.stdin.write(frame(*record))
                    core.stdin.flush()
            finally:
                core.stdin.close()

        Thread(target=forward_requests, daemon=True).start()
        sys.stdout.buffer.write(core.stdout.readline())
        sys.stdout.buffer.flush()
        while record := read_frame(core.stdout):
            channel, kind, body = record
            if channel == kind == 0:
                msg = json.loads(body)
                request = msg.get('id')
                method, eligible = pending.pop(request, (None, None))
                result = msg.get('result')
                outcome = 'core-error' if 'error' in msg else 'core-success'
                if eligible is not None and gate.hold(eligible, request, record, result):
                    continue
                if method == 'terminal.list' and result is not None:
                    if (root / 'fail-list').exists():
                        error = dict(jsonrpc='2.0', id=request,
                                     error=dict(code=-32603, message='Kelpi replay: terminal.list unavailable'))
                        record = (channel, kind, json.dumps(error).encode())
                        outcome = 'injected-error'
                    print(connection, outcome, request, file=trace)
                deliver(record)
                if method:
                    terminals = result.get('terminals', [result]) if isinstance(result, dict) else []
                    witness(log, 'reply', connection=connection, request=request, method=method, outcome=outcome,
                            terminals=[terminal_summary(t) for t in terminals if 'address' in t])
                if method == 'terminal.list' and outcome == 'core-success' and result is not None:
                    if any(t.get('name') == 'status-invalidation' for t in result['terminals']):
                        (root / 'invalidation-seen').touch()
            else:
                deliver(record)
        witness(log, 'eof', connection=connection)


def terminal_summary(t):
    status = t.get('status') or {}
    return dict(address=t['address'], name=t.get('name'), state=t.get('state'), pid=t.get('pid'),
                foreground=(t.get('foreground') or {}).get('pid'), pi_status=status.get('state'))


def monitor(fixture):
    from pathlib import Path

    root = fixture.ROOT
    entries = json.loads(fixture.STATE.read_text())
    deadline = time.monotonic() + 225
    previous = None
    last = 0
    while time.monotonic() < deadline and not (root / 'monitor-stop').exists():
        sockets = [line.split(maxsplit=7) for line in Path('/proc/net/unix').read_text().splitlines()[1:]]
        agents = []
        for entry in entries:
            pid = entry['pid']
            path = fixture.bridge_path(pid)
            try:
                ticks = fixture.ticks(pid)
            except FileNotFoundError:
                ticks = None
            matching = [row for row in sockets if len(row) == 8 and row[7] == str(path)]
            agents.append(dict(terminal=entry['terminal'], pid=pid, ticks=ticks,
                               listening=any(int(row[3], 16) & 0x10000 for row in matching),
                               unix_states=sorted(row[5] for row in matching)))
        state = dict(pi=agents, hold=(root / 'hold-tail').exists(), fragment=(root / 'first-fragment').exists(),
                     model_bytes=(root / 'requests.jsonl').stat().st_size)
        now = time.monotonic()
        if state != previous or now - last >= 5:
            witness(sys.stdout, 'bridge-socket-sample', **state)
            previous, last = state, now
        time.sleep(.25)


def verify_trace(root, fault):
    rows = [line.split() for line in (root / 'list-trace').read_text().splitlines()]
    assert len({row[0] for row in rows}) == 1, rows
    events = [row[1] for row in rows]
    assert events.count('open') == 1 and events[0] == 'open', rows
    if fault:
        first = events.index('injected-error')
        last = len(events) - 1 - events[::-1].index('injected-error')
        assert 'core-success' in events[:first] and 'core-success' in events[last + 1:], rows
    else:
        assert 'injected-error' not in events and events.count('core-success') >= 2, rows
    assert (root / 'invalidation-seen').is_file()
    assert (root / 'hold-tail').exists() and (root / 'first-fragment').is_file()
    print('Same Android Core proxy:', '; '.join(' '.join(row) for row in rows))


def verify_turn(fixture, prompt):
    root = fixture.ROOT
    requests = [json.loads(line) for line in (root / 'requests.jsonl').read_text().splitlines()]
    assert len(requests) == 1 and json.dumps(requests[0]['user_messages']).count(prompt) == 1
    records = [json.loads(line) for line in (root / 'Alpha/session.jsonl').read_text().splitlines()]
    receipts = [r for r in records if r.get('customType') == 'kelpi-s02-prompt']
    assert len(receipts) == 1 and json.dumps(receipts[0]['content']).count(prompt) == 1
    assert f'W01 reply {prompt}' in json.dumps(records)
    print('One Alpha prompt receipt and matching model request; expected reply in Alpha journal')


def main(fixture, action, *args):
    root = fixture.ROOT
    match action, args:
        case 'status-proxy', ():
            proxy(root)
        case 'status-start', ():
            fixture.start(status=True)
        case 'status-start', ('activity',):
            fixture.start(status=True, activity=True)
        case 'status-start', ('history',):
            fixture.start(activity=True, history_fixture=True)
        case 'status-open-dialog', ():
            fixture.run('hc', 'send', fixture.alpha_entry()['terminal'], '/inbox-confirm')
        case 'status-dismiss-dialog', ():
            fixture.run('hc', 'keys', fixture.alpha_entry()['terminal'], 'esc')
        case 'status-snapshot', ():
            fixture.snapshot(status=True)
        case 'status-hold', ():
            (root / 'hold-tail').touch(exist_ok=False)
        case 'status-witness', ():
            (root / 'witness').touch(exist_ok=False)
        case 'status-monitor', ():
            monitor(fixture)
        case 'status-arm', (mode,) if mode in ('fault', 'no-fault'):
            fixture.wait(lambda: (root / 'first-fragment').is_file(), 'first model fragment')
            if mode == 'fault':
                (root / 'fail-list').touch(exist_ok=False)
            fixture.run('hc', 'run', '--bg', '--no-parent', '--name', 'status-invalidation', '/bin/sh', '-c', 'sleep 600')
            if mode == 'fault':
                fixture.wait(lambda: ' injected-error ' in (root / 'list-trace').read_text(), 'injected list error')
            else:
                fixture.wait(lambda: (root / 'invalidation-seen').is_file(), 'unmodified list after terminal creation')
        case 'status-clear', ():
            (root / 'fail-list').unlink()
        case 'status-trace', (mode,) if mode in ('fault', 'no-fault'):
            verify_trace(root, mode == 'fault')
        case 'status-release', ():
            (root / 'hold-tail').unlink()
        case 'status-verify', (prompt,):
            verify_turn(fixture, prompt)
        case ('status-get-arm' | 'status-get-release' | 'status-get-recovered'), ():
            import get_once

            get_once.run(fixture, action)
        case _:
            raise ValueError(action)
