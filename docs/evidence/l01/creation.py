import copy
import json
import os
import socket
import subprocess
import sys
import time
import uuid


if not __debug__ or os.getppid() != 1 or os.environ.get('HC_SOCKET') != '/tmp/run/l01.sock':
    sys.exit('refusing to run outside the isolated creation.sh launcher with assertions enabled')


def command(*args):
    out = subprocess.check_output(args, text=True)
    print('COMMAND', json.dumps(args), out.strip(), flush=True)
    return out


def rpc(method, params):
    request = {'jsonrpc': '2.0', 'id': 1, 'method': method, 'params': params}
    with socket.socket(socket.AF_UNIX) as sock:
        sock.settimeout(5)
        sock.connect(os.environ['HC_SOCKET'])
        sock.sendall((json.dumps(request) + '\n').encode())
        line = sock.makefile().readline()
    response = json.loads(line)
    print('RPC', json.dumps(request, sort_keys=True), '=>', line.strip(), flush=True)
    return response


def get():
    return rpc('doc.get', {'name': 'herdr-app'})['result']


def poll(predicate):
    for _ in range(100):
        value = get()
        if predicate(value):
            return value
        time.sleep(.1)
    raise RuntimeError('document condition timed out')


if sys.argv[1:] == ['--verify-reopen']:
    with open('/tmp/expected.json') as f:
        expected = json.load(f)
    listing = json.loads(command('herdr-app', 'ls'))
    matches = [s for s in listing['spaces'] if s['id'] == expected['space']]
    assert len(matches) == 1, matches
    tabs = [t for t in matches[0]['tabs'] if t['id'] == expected['tab']]
    assert len(tabs) == 1, tabs
    assert sum(t['pane'] == expected['pane'] and t['terminal'] == expected['terminal'] for t in tabs[0]['terminals']) == 1
    assert sum(s['id'] == expected['original'] for s in listing['spaces']) == 1
    print('reopened CLI: exact Space, tab, pane, terminal and original Space identities verified', flush=True)
    sys.exit(0)

initial = rpc('terminal.list', {})['result']
assert initial['terminals'] == [] and initial['machines'] == []
created = json.loads(command('herdr-app', 'do', 'space.new', '--name', 'L01-Original', '--folder', '/tmp/home', '--argv', '["/bin/sh"]'))
space = created['space']
baseline = poll(lambda d: any(s['id'] == space for s in d['value']['spaces']))
command('hc', 'run', '--bg', '--no-parent', '--name', 'l01-created-terminal', '--cwd', '/tmp/home', '/bin/sh')
terminal = rpc('terminal.get', {'terminal': 'l01-created-terminal'})['result']['address']
command('herdr-app', 'do', 'space.rename', '--id', space, '--name', 'L01-Desktop-Renamed')
renamed = poll(lambda d: any(s['id'] == space and s['name'] == 'L01-Desktop-Renamed' for s in d['value']['spaces']))
assert renamed['version'] > baseline['version']
# Build a new Space by copying a real desktop-produced shape and replacing IDs.
def new_space(doc):
    source = next(s for s in doc['spaces'] if s['id'] == space)
    clone = copy.deepcopy(source)
    clone['id'] = 'sp' + uuid.uuid4().hex
    clone['name'] = 'L01-Created-by-doc-set'
    # The pane refers to a separate, previously unplaced disposable terminal.
    for tab in clone['tabs']:
        tab['id'] = 'tb' + uuid.uuid4().hex
        tab['root']['id'] = tab['id']
        for pane in tab['root']['children']:
            pane['id'] = 'p' + uuid.uuid4().hex
            pane['content']['terminal'] = terminal
    doc['spaces'].append(clone)
    return clone['id']

stale = copy.deepcopy(baseline['value'])
new_space(stale)
conflict = rpc('doc.set', {'name': 'herdr-app', 'version': baseline['version'], 'value': stale})
assert conflict.get('error') == {
    'code': -32000,
    'data': {'hint': 'read doc.get and retry with its version', 'kind': 'conflict'},
    'message': f'document "herdr-app" is at version {renamed["version"]}, not {baseline["version"]}',
}, conflict
post_conflict = get()
assert post_conflict == renamed, 'stale write changed document'
new_value = copy.deepcopy(post_conflict['value'])
new_id = new_space(new_value)
result = rpc('doc.set', {'name': 'herdr-app', 'version': post_conflict['version'], 'value': new_value})
assert 'result' in result, result
final = poll(lambda d: any(s['id'] == new_id for s in d['value']['spaces']))
assert final['value'] == new_value, 'successful write did not preserve the complete expected value'
created_space = next(s for s in final['value']['spaces'] if s['id'] == new_id)
tab = created_space['tabs'][0]
expected = {'space': new_id, 'tab': tab['id'], 'pane': tab['root']['children'][0]['id'], 'terminal': terminal, 'original': space}
with open('/tmp/expected.json', 'w') as f:
    json.dump(expected, f)
# Verify the document remains at the observed value on every sample, then inspect
# the still-running desktop's separate model for the entire bounded interval.
seen = []
for _ in range(9):
    assert get() == final, 'document changed during observation'
    listing = json.loads(command('herdr-app', 'ls'))
    matches = [s for s in listing['spaces'] if s['id'] == new_id]
    assert len(matches) <= 1, 'duplicate Space identity in CLI'
    seen.append(bool(matches))
    time.sleep(.25)
print('running CLI: presence by sample (9 samples, 0.25 seconds apart):', seen, flush=True)
if not seen[0] and any(seen):
    print('running CLI: initially absent, later present', flush=True)
elif not any(seen):
    print('running CLI: absent throughout the bounded window (changed observation)', flush=True)
else:
    print('running CLI: present on first sample (changed observation)', flush=True)
