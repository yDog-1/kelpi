#!/usr/bin/env python3
"""Local-only Pi 1.10.0 saved-history continuation proof; no production entry point."""

import argparse
from contextlib import contextmanager
from dataclasses import dataclass, replace
import hashlib
import json
import os
from pathlib import Path
import select
import subprocess
import tempfile
import time


@dataclass(frozen=True)
class Selection:
    host: str
    root: Path
    name: str
    revision: tuple


def revision(info):
    # Same fields as the Kelpi saved-history reader, in the same order.
    return info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns


def snapshot(selected, host, root, name):
    # The caller can only supply the scope it has already approved. The probe
    # controls this private tree; this is not a replacement for the SSH reader.
    if (host, root, name) != (selected.host, selected.root, selected.name):
        raise ValueError('scope mismatch')
    path = root / name
    with path.open('rb') as source:
        if revision(os.fstat(source.fileno())) != selected.revision:
            raise ValueError('stale revision')
        data = source.read()
        if (len(data) != selected.revision[2]
                or revision(os.fstat(source.fileno())) != selected.revision
                or revision(path.stat()) != selected.revision):
            raise ValueError('stale revision')
    validate_snapshot(data)
    return data


def rejected(selected, host, root, name, reason):
    try:
        snapshot(selected, host, root, name)
    except ValueError as error:
        assert str(error) == reason, error
    else:
        raise AssertionError(f'expected refusal: {reason}')


@contextmanager
def rpc(command, options):
    with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, **options) as process:
        buf = b''

        def ask(kind, **fields):
            nonlocal buf
            request = dict(type=kind, id=kind, **fields)
            process.stdin.write(json.dumps(request).encode() + b'\n')
            process.stdin.flush()
            deadline = time.monotonic() + 15
            while True:
                if b'\n' in buf:
                    line, buf = buf.split(b'\n', 1)
                    reply = json.loads(line)
                    if reply.get('type') == 'response' and reply.get('id') == kind:
                        assert reply['success'], reply
                        return reply.get('data')
                else:
                    remaining = deadline - time.monotonic()
                    assert remaining > 0 and select.select([process.stdout], [], [], remaining)[0], kind
                    chunk = os.read(process.stdout.fileno(), 65536)
                    assert chunk, f'EOF before {kind} response'
                    buf += chunk

        try:
            yield ask
        finally:
            try:
                process.communicate(timeout=15)
            except subprocess.TimeoutExpired:
                process.kill()
                process.communicate()
                raise
    assert process.returncode == 0, process.returncode


def invalid_constant(value):
    raise ValueError(f'invalid JSON constant: {value}')


def entries(data):
    if not data.endswith(b'\n'):
        raise ValueError('unterminated snapshot')
    try:
        return [json.loads(line, parse_constant=invalid_constant)
                for line in data.decode('utf-8').split('\n')[:-1]]
    except ValueError as error:
        raise ValueError('malformed snapshot') from error


def validate_snapshot(data):
    # Validate only the v3 record envelopes and linear chain this fixture uses.
    header, *records = entries(data)
    if (not isinstance(header, dict) or header.get('type') != 'session'
            or header.get('version') != 3 or not isinstance(header.get('id'), str)):
        raise ValueError('malformed snapshot')
    parent = None
    seen = set()
    for record in records:
        if not isinstance(record, dict):
            raise ValueError('malformed snapshot')
        entry_id = record.get('id')
        if (not isinstance(entry_id, str) or not entry_id or entry_id in seen
                or 'parentId' not in record or record['parentId'] != parent):
            raise ValueError('malformed snapshot')
        kind = record.get('type')
        if not ((kind == 'message' and isinstance(record.get('message'), dict))
                or (kind == 'session_info' and isinstance(record.get('name'), str))
                or (kind == 'thinking_level_change' and isinstance(record.get('thinkingLevel'), str))):
            raise ValueError(f'malformed snapshot: unsupported fixture record {kind!r}')
        seen.add(entry_id)
        parent = entry_id


def run(pi, core, scratch):
    env = {'PATH': os.environ['PATH'], 'HOME': str(scratch), 'LANG': 'C.UTF-8',
           'TERM': 'xterm-256color', 'XDG_RUNTIME_DIR': str(scratch),
           'NO_COLOR': '1'}
    for kind in ('CONFIG', 'DATA', 'STATE', 'CACHE'):
        env[f'XDG_{kind}_HOME'] = str(scratch / kind.lower())
    options = dict(cwd=scratch, env=env)
    # Do not execute a PATH launcher or wrapper that could inject credentials.
    with open(pi, 'rb') as executable:
        assert hashlib.file_digest(executable, 'sha256').hexdigest() == (
            '55b700996ae5b4c6bc4e6f24dfe85a02326198b49d9b3b69fec1231eaeb6e6a4'
        ), 'expected the direct Pi executable used by H01'
    for executable, version in ((pi, '1.10.0'), (core, 'hc 0.1.23')):
        found = subprocess.check_output([executable, '--version'], timeout=15, **options).decode().strip()
        assert found == version, f'expected {version}, got {found}'
    print('Pi 1.10.0; hc 0.1.23')
    common = [pi, '--offline', '--agent-dir', str(scratch / 'agent'), '--no-extensions',
              '--no-mcp', '--no-skills', '--no-prompt-templates', '--no-context-files',
              '--no-approve', '--mode', 'rpc']

    sid = '504be732-3d4c-4b3d-b905-35cb272a9e88'
    host, name = 'synthetic-saved-host', 'same.jsonl'

    def fixture(label):
        root = scratch / label
        root.mkdir()
        path = root / name
        records = [
            dict(type='session', version=3, id=sid, timestamp='2024-01-01T00:00:00.000Z', cwd=str(scratch)),
            dict(type='message', id='aaaabbbb', parentId=None, timestamp='2024-01-01T00:00:01.000Z',
                 message=dict(role='user', content=f'synthetic {label} prompt', timestamp=1704067201000)),
            dict(type='message', id='ccccdddd', parentId='aaaabbbb', timestamp='2024-01-01T00:00:02.000Z',
                 message=dict(role='assistant', content=[dict(type='text', text=f'synthetic {label} reply')],
                              api='openai-completions', provider='synthetic', model='synthetic',
                              stopReason='stop', timestamp=1704067202000,
                              usage=dict(input=0, output=0, cacheRead=0, cacheWrite=0, totalTokens=0,
                                         cost=dict(input=0, output=0, cacheRead=0, cacheWrite=0, total=0)))),
        ]
        path.write_text(''.join(json.dumps(record) + '\n' for record in records), encoding='utf-8')
        return path

    def select_file(path):
        return Selection(host, path.parent, path.name, revision(path.stat()))

    def stage(label, data):
        directory = scratch / label
        directory.mkdir(mode=0o700)
        source = directory / 'snapshot.jsonl'
        source.write_bytes(data)
        source.chmod(0o400)
        return source

    project = scratch / 'new-project'
    project.mkdir()
    fork_options = dict(options, cwd=project)

    def fork(label, source, originals, *, lose_reply=False):
        data = source.read_bytes()
        target = scratch / label
        target.mkdir(mode=0o700)
        command = [*common, '--session-dir', str(target), '--fork', str(source)]
        # Use a fresh baseline for every attempt, after any intentional owner append.
        original_before = {path: (revision(path.stat()), path.read_bytes()) for path in originals}
        if lose_reply:
            # Simulate a lost application receipt, not a network failure: the
            # command runs once, but the caller gets no RPC reply to interpret.
            subprocess.run(command, input=b'{"type":"get_state"}\n', stdout=subprocess.DEVNULL,
                           check=True, timeout=15, **fork_options)
        else:
            with rpc(command, fork_options) as ask:
                state = ask('get_state')
                assert state['sessionId'] != sid
                assert [m['content'] for m in ask('get_messages')['messages']] == [
                    e['message']['content'] for e in entries(data) if e['type'] == 'message']
        for path, (expected_revision, expected_bytes) in original_before.items():
            assert path.read_bytes() == expected_bytes, f'fork changed original bytes: {path}'
            assert revision(path.stat()) == expected_revision, f'fork changed original revision: {path}'
        # Inspect artifacts as the verifier, not as a retry or a caller receipt.
        child, = target.glob('*.jsonl')
        header, *records = entries(child.read_bytes())
        assert header['id'] != sid and Path(header['cwd']) == project
        assert Path(header['parentSession']) == source
        assert records == entries(data)[1:]
        if not lose_reply:
            assert child == Path(state['sessionFile']) and header['id'] == state['sessionId']
        assert source.read_bytes() == data
        return header['id']

    invalid = fixture('invalid')
    complete = invalid.read_bytes()
    invalid.write_bytes(complete[:-1])
    rejected(select_file(invalid), host, invalid.parent, name, 'unterminated snapshot')
    invalid.write_bytes(complete + b'{"type":\n')
    rejected(select_file(invalid), host, invalid.parent, name, 'malformed snapshot')
    print('PASS: unterminated and malformed snapshots refused before staging or invoking Pi')

    ended, live = fixture('ended'), fixture('live')
    originals = (ended, live)
    with rpc([*common, '--session', str(ended)], options) as ask:
        assert ask('get_state')['sessionFile'] == str(ended)
    # We observed the only owner exit; don't infer that for any other file.
    ended_selection = select_file(ended)
    ended_bytes = snapshot(ended_selection, host, ended.parent, name)
    ended_stage = stage('ended-input', ended_bytes)
    ended_id = fork('ended-output', ended_stage, originals)
    with rpc([*common, '--session', str(live)], options) as ask:
        assert ask('get_state')['sessionFile'] == str(live)
        assert entries(live.read_bytes())[0]['id'] == entries(ended_bytes)[0]['id'] == sid
        rejected(ended_selection, 'other-host', ended.parent, name, 'scope mismatch')
        rejected(ended_selection, host, live.parent, name, 'scope mismatch')
        rejected(replace(ended_selection, root=live.parent), host, live.parent, name, 'stale revision')
        rejected(ended_selection, host, ended.parent, 'other.jsonl', 'scope mismatch')

        old_live = select_file(live)
        ask('set_session_name', name='selected synthetic live revision')
        rejected(old_live, host, live.parent, name, 'stale revision')
        print('PASS: duplicate ID and filename did not override host/root/path/revision; stale selection refused')
        live_bytes = snapshot(select_file(live), host, live.parent, name)
        live_stage = stage('live-input', live_bytes)
        ask('set_session_name', name='later live revision; not selected')
        assert live.read_bytes() != live_bytes
        live_id = fork('live-output', live_stage, originals)
        assert ended_id != live_id
        assert ask('get_state')['sessionName'] == 'later live revision; not selected'
        print('PASS: ended and advancing live snapshots forked into new IDs; original bytes and revisions unchanged')
        # Acquire ownership after snapshot selection, never as a second owner.
        with rpc([*common, '--session', str(ended)], options) as new_owner:
            assert new_owner('get_state')['sessionFile'] == str(ended)
            new_owner('set_session_name', name='new owner of formerly ended file')
            rejected(ended_selection, host, ended.parent, name, 'stale revision')
            unknown_id = fork('unknown-output', ended_stage, originals, lose_reply=True)
            assert unknown_id not in (ended_id, live_id)
        print('PASS: later owner left alone; discarded receipt left one new artifact, no retry')


if __name__ == '__main__':
    if not __debug__:
        raise SystemExit('Run without Python optimization')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pi', required=True, help='path to the direct Pi 1.10.0 executable')
    parser.add_argument('--core', default='herdr-core', help='Core 0.1.23 executable (only --version is run)')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix='kelpi-h02-continuation-') as tmp:
        run(str(Path(args.pi).resolve(strict=True)), args.core, Path(tmp))
