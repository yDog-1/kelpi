#!/usr/bin/env python3
"""Drive the W01 stale-send check from a disposable scratch directory."""

import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

ADB = [os.environ['ADB'], '-H', '127.0.0.1', '-P', '20738', '-s', 'emulator-5690']
STATE = Path('stale-send.json')
REASON = 'Space membership unverified. To send directly, select the agent in All terminals.'


def run(*args):
    return subprocess.check_output([*ADB, *args], timeout=25, text=True).strip()


def shell(command):
    return run('shell', command)


def nodes():
    shell('rm -f /data/local/tmp/w01.xml && uiautomator dump /data/local/tmp/w01.xml')
    xml = run('exec-out', 'cat', '/data/local/tmp/w01.xml')
    return [node.attrib for node in ET.fromstring(xml).iter('node')]


def find(ns, key, value, enabled=None):
    return next((n for n in ns if n.get(key) == value
                 and n.get('bounds') != '[0,0][0,0]'
                 and (enabled is None or n.get('enabled') == str(enabled).lower())), None)


def lookup(key, value, tries=12, enabled=None):
    for _ in range(tries):
        node = find(nodes(), key, value, enabled)
        if node:
            return node
        time.sleep(.35)
    raise RuntimeError(f'No visible node {key}={value!r}, enabled={enabled}')


def center(node):
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', node['bounds']))
    if x2 <= x1 or y2 <= y1:
        raise RuntimeError(f'Invalid bounds: {node["bounds"]}')
    return [(x1 + x2) // 2, (y1 + y2) // 2]


def tap(node, before_input=None):
    x, y = center(node)
    if before_input:
        before_input()
    shell(f'input tap {x} {y}')
    time.sleep(.3)


def enabled_send(ns):
    label = find(ns, 'text', 'Send')
    if label is None:
        return None
    x, y = center(label)
    for node in ns:
        if node.get('class') != 'android.widget.Button' or node.get('enabled') != 'true':
            continue
        x1, y1, x2, y2 = map(int, re.findall(r'\d+', node['bounds']))
        if x1 <= x < x2 and y1 <= y < y2:
            return node
    return None


def input_text(text):
    if not re.fullmatch(r'[A-Za-z0-9 _.-]+', text):
        raise ValueError('Text must contain only ASCII letters, digits, spaces, _, . or -')
    commands = [f"input text {shlex.quote('%s' if char == ' ' else char)}; sleep .1" for char in text]
    shell('; '.join(commands))


def fill(label, text):
    tap(lookup('text', label))
    for offset in range(0, len(text), 32):
        chunk = text[offset:offset + 32].replace(' ', '%s')
        shell(f"input text {shlex.quote(chunk)}")
        if offset + 32 < len(text):
            time.sleep(.15)
    shell('input keyevent KEYCODE_BACK')
    time.sleep(.4)


def fill_port():
    tap(lookup('text', 'Port'))
    for _ in range(6):
        field = next((n for n in nodes() if n.get('class') == 'android.widget.EditText'
                      and n.get('focused') == 'true'), None)
        if not field:
            raise RuntimeError('Port field did not take focus')
        value = field['text']
        if value == '22222':
            shell('input keyevent KEYCODE_BACK')
            lookup('text', value)
            return
        if value:
            if not value.isdigit() or len(value) > 8:
                raise RuntimeError('Unexpected Port field')
            shell('input keyevent KEYCODE_MOVE_END')
            for _ in value:
                shell('input keyevent KEYCODE_DEL')
        else:
            input_text('22222')
    raise RuntimeError('Port did not settle at 22222')


def load():
    return json.loads(STATE.read_text())


def save(state):
    STATE.write_text(json.dumps(state) + '\n')


def select_scope(scope):
    selector = next((n for n in nodes() if n.get('content-desc', '').startswith('Space: ')), None)
    if not selector:
        raise RuntimeError('Space selector is not visible')
    if selector.get('content-desc') != 'Space: ' + scope:
        tap(selector)
        tap(lookup('text', scope))
    lookup('content-desc', 'Space: ' + scope)


def select_terminal(address):
    selected = address + ' (selected)'
    if not find(nodes(), 'text', selected):
        tap(lookup('text', address))
    lookup('text', selected)


def assert_context(ns, state, scope):
    if not find(ns, 'content-desc', 'Space: ' + scope):
        raise RuntimeError(f'Wrong or missing selected scope: {scope}')
    if not find(ns, 'text', state['address'] + ' (selected)'):
        raise RuntimeError('Expected terminal is not selected')


def ready(state, scope):
    for _ in range(24):
        ns = nodes()
        assert_context(ns, state, scope)
        if (find(ns, 'text', 'Ready to send') or find(ns, 'text', 'Response finished')) and find(ns, 'text', 'Message'):
            return
        time.sleep(.35)
    raise RuntimeError('Selected chat or message field did not become ready')


def draft(state, text):
    ns = nodes()
    assert_context(ns, state, state['space'])
    if not any(find(ns, 'text', status) for status in ('Ready to send', 'Response finished')):
        raise RuntimeError('Chat is not ready to edit')
    tap(lookup('text', 'Message'))
    input_text(text)
    shell('input keyevent KEYCODE_BACK')
    previous = None
    for _ in range(20):
        ns = nodes()
        assert_context(ns, state, state['space'])
        send = enabled_send(ns)
        if find(ns, 'text', text) and send:
            if previous == send['bounds']:
                return send
            print('Waiting for stable Send bounds after keyboard dismissal:', send['bounds'])
            previous = send['bounds']
        time.sleep(.35)
    relevant = [(n.get('text'), n.get('content-desc'), n.get('class'), n.get('enabled'), n.get('bounds'))
                for n in ns if n.get('package') == 'jp.ydog.kelpi']
    raise RuntimeError(f'Draft or enabled Send was not visible: {relevant!r}')


def answer(state, scope, prompt):
    marker = 'W01 reply ' + prompt
    for _ in range(24):
        ns = nodes()
        assert_context(ns, state, scope)
        if find(ns, 'text', 'Response finished') and find(ns, 'text', marker):
            print('Response finished with matching answer:', marker)
            return
        time.sleep(.35)
    raise RuntimeError('Missing prompt-specific finished answer')


def save_and_connect():
    for _ in range(3):
        button = find(nodes(), 'text', 'Save & Connect', True)
        if button:
            tap(button)
            break
        shell('input swipe 450 1580 450 650 450')
    else:
        raise RuntimeError('Save & Connect not enabled/visible')
    lookup('text', 'Connected')
    lookup('text', 'Select a session')


def main():
    command, *args = sys.argv[1:]
    if command == 'start' and not args:
        shell('wm density 280')
        time.sleep(1)
        fill('Host', '127.0.0.1')
        fill_port()
        fill('Username', 'w01')
        advanced = find(nodes(), 'text', 'Advanced: paste a host key', enabled=True)
        if advanced:
            tap(advanced)
        pin = Path('server.pub').read_text().strip()
        fill('SSH host public key', pin)
        shell('input swipe 450 1540 450 930 450')
        fingerprint = subprocess.check_output(['ssh-keygen', '-lf', 'server.pub'], text=True).split()[1]
        lookup('text', 'Host fingerprint: ' + fingerprint)
        tap(lookup('class', 'android.widget.CheckBox'))
        tap(lookup('text', 'Generate key'))
        for _ in range(5):
            for node in nodes():
                text = node.get('text', '')
                if (re.fullmatch(r'ssh-rsa [A-Za-z0-9+/=]+(?: [a-zA-Z0-9@_.-]+)?', text)
                        and text.split()[1] != pin.split()[1]):
                    Path('kelpi.pub').write_text(text + '\n')
                    print('Host fingerprint verified; generated kelpi.pub')
                    return
            shell('input swipe 450 1580 450 650 450')
        raise RuntimeError('Generated public key was not visible')
    elif command == 'connect' and len(args) == 2:
        address, space = args
        save_and_connect()
        lookup('text', address)
        select_scope(space)
        select_terminal(address)
        state = {'address': address, 'space': space}
        ready(state, space)
        save(state)
        print(f'Connected and ready: {space} / {address}')
    elif command == 'positive' and len(args) == 1:
        state = load()
        ready(state, state['space'])
        tap(draft(state, args[0]))
        answer(state, state['space'], args[0])
    elif command == 'stage' and len(args) == 1:
        state = load()
        # A new stage is only allowed after an earlier attempt has completed.
        if state.get('status') in ('staged', 'tapped', 'rejected', 'prepared', 'submitting'):
            raise RuntimeError('An attempt is already in progress')
        ready(state, state['space'])
        draft(state, args[0])
        state.update(text=args[0], status='staged')
        save(state)
        print('Staged draft with Send enabled')
    elif command == 'tap':
        if args and args[0] != '--arm-ssh':
            raise RuntimeError('Unexpected tap arguments')
        if args and len(args) == 1:
            raise RuntimeError('Missing SSH arguments for trace arming')
        state = load()
        if state.get('status') != 'staged':
            raise RuntimeError('No staged attempt to tap')
        ns = nodes()
        assert_context(ns, state, state['space'])
        send = enabled_send(ns)
        if not send or not find(ns, 'text', state['text']):
            raise RuntimeError('Staged draft or enabled Send missing after park')
        print('After park: still selected, staged draft intact and Send enabled')
        # Mark first so a failed/uncertain adb call cannot be retried accidentally.
        state['status'] = 'tapped'
        save(state)
        def arm():
            subprocess.run(['ssh', *args[1:], 'w01@127.0.0.1',
                            'touch ~/.w01-stale-send/tap-arm'], check=True, timeout=120)

        tap(send, before_input=arm if args else None)
        print('Tapped enabled Send on the stale selection')
    elif command == 'reject' and not args:
        state = load()
        if state.get('status') != 'tapped':
            raise RuntimeError('Send on the stale selection has not been tapped')
        started = time.monotonic()
        deadline = started + 22  # 10s discovery + 5s membership check, plus UI propagation.
        while time.monotonic() < deadline:
            ns = nodes()
            failed = bool(find(ns, 'text', 'Send failed.'))
            membership = bool(find(ns, 'text', REASON))
            retained = bool(find(ns, 'text', state['text']))
            print(f'Post-tap +{time.monotonic() - started:.1f}s:', {
                'space': bool(find(ns, 'content-desc', 'Space: ' + state['space'])),
                'selected': bool(find(ns, 'text', state['address'] + ' (selected)')),
                'sending': bool(find(ns, 'text', 'Sending…')),
                'failed': failed, 'membership': membership, 'draft': retained,
            }, flush=True)
            assert_context(ns, state, state['space'])
            if failed and membership:
                if not retained:
                    raise RuntimeError('Rejected draft is not retained')
                state['status'] = 'rejected'
                save(state)
                print('Phase.Rejected: Send failed.', REASON, 'Draft retained.')
                return
            time.sleep(.35)
        raise RuntimeError('Exact Phase.Rejected reason and Send failed. were not visible together')
    elif command == 'prepare' and not args:
        state = load()
        if state.get('status') != 'rejected':
            raise RuntimeError('Exact rejection has not been verified')
        select_scope('All terminals')
        select_terminal(state['address'])
        for _ in range(24):
            ns = nodes()
            assert_context(ns, state, 'All terminals')
            send = enabled_send(ns)
            if send and find(ns, 'text', state['text']):
                break
            time.sleep(.35)
        else:
            raise RuntimeError('Retained draft and enabled Send not visible in All terminals')
        print('All terminals shows the unchanged draft')
        tap(lookup('text', 'Message'))
        shell('input keyevent KEYCODE_MOVE_END')
        input_text(' directmarker')
        shell('input keyevent KEYCODE_BACK')
        state['direct'] = state['text'] + ' directmarker'
        lookup('text', state['direct'])
        state['status'] = 'prepared'
        save(state)
        print('All terminals ready with direct marker; no direct tap yet')
    elif command == 'direct' and not args:
        state = load()
        if state.get('status') != 'prepared':
            raise RuntimeError('Direct send was not prepared')
        ns = nodes()
        assert_context(ns, state, 'All terminals')
        send = enabled_send(ns)
        if not send or not find(ns, 'text', state['direct']) or find(ns, 'text', 'W01 reply ' + state['direct']):
            raise RuntimeError('Marked draft changed or answer already present')
        state['status'] = 'submitting'
        save(state)
        tap(send)
        print('Tapped direct Send in All terminals', flush=True)
        answer(state, 'All terminals', state['direct'])
        state['status'] = 'complete'
        save(state)
        print('Explicit All terminals submit completed')
    else:
        raise SystemExit('Usage: ui.py start | connect ADDRESS SPACE | positive TEXT | stage TEXT | tap [--arm-ssh SSH_OPTIONS...] | reject | prepare | direct')


if __name__ == '__main__':
    main()
