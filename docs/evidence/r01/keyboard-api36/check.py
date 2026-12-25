"""Check samples inside the disposable keyboard lease."""

import hashlib
import json
from pathlib import Path
import sys


def identity(name):
    return [(v['address'], v['state'], v['pid'], v['foreground']['pid'])
            for v in map(json.loads, Path(name).read_text().splitlines())]


def turns(name):
    events = []
    for item in map(json.loads, Path(name).read_text().splitlines()):
        message = item.get('message', {})
        if item['type'] == 'custom_message':
            events.append((item['customType'], item['content']))
        if message.get('role') in ('user', 'assistant'):
            events.append((message['role'], message['content'][0]['text']))
    return events


if not __debug__:
    sys.exit('Assertions must be enabled')
fixture = json.loads(Path('fixture.json').read_text())[0]
pid, ticks = fixture['pid'], fixture['startTicks']
assert fixture['terminal'] == 't2'
initial = identity('initial-id')
assert len(initial) == 2 and initial[0] == ('t2', 'live', pid, pid)
assert initial[1][:2] == ('t1', 'live')
tokens = [sys.argv[1], 'kelpiethzdls', 'kelpivczvrwz']
shell = ['wyukcrq', 'coigdrj']
digest = hashlib.sha256(Path('ime.jsonl').read_bytes().splitlines(True)[0]).hexdigest()
print(f't2 Pi PID {pid} start ticks {ticks}; session header SHA256', digest)

for i, name in enumerate(['before', 'ime', 'keys', 'shell', 'final', 'detached']):
    head, body = Path(name).read_text().split('== t1\n')
    t1, t2 = body.split('== t2\n')
    listing, header, start, *requests = head.splitlines()
    assert sorted((v['address'], v['state']) for v in json.loads(listing)['terminals']) == [
        ('t1', 'live'), ('t2', 'live')]
    assert header.split()[0] == digest and start == ticks
    n = min(i + 1, 3)
    k = min(max(i - 2, 0), 2)
    latest = [json.loads(r)['user_messages'][-1][0]['text'] for r in requests]
    assert latest == tokens[:n], name
    assert t1.strip() == ''.join(f'sh-5.3$ echo {s}\n{s}\n' for s in shell[:k]) + 'sh-5.3$', name
    assert not any(s in t2 for s in shell), name
    assert all(('W01 reply ' + t in t2) == (j < n) for j, t in enumerate(tokens)), name
    events = turns(name + '.jsonl')
    expected = []
    for j, token in enumerate(tokens[:n]):
        expected.append(('user' if j else 'kelpi-s02-prompt', token))
        expected.append(('assistant', 'W01 reply ' + token))
    assert events == expected, name
    if i >= 2:
        assert Path(name + '.jsonl').read_bytes() == Path('keys.jsonl').read_bytes(), name
    print(name, 'PASS latest user per request:', *latest, '| t1 standalone outputs:', *shell[:k])

for name in ['end-id', 'detached-id']:
    ids = identity(name)
    assert ids == initial, name
    print(name, 'address/state/PID/foreground PID:', ids)
print('Pi transcript (role or customType, text); byte-identical from keys through detached:')
for role, value in events:
    print(role, value)
print('hc read t1 --lines 100 (detached)')
print(t1.strip())
print('hc read t2 --lines 100 (detached; matching lines only)')
for line in t2.splitlines():
    if any(t in line for t in tokens):
        print(line.strip())
print('PASS: exact shell history; no shell token in t2; request order, Pi turns, replies and identity matched')
