#!/usr/bin/env python3
"""Drive the reconnect scenario after the Android-Core replay provisions Kelpi."""
import argparse
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = 'jp.ydog.kelpi'
COMPONENT = PACKAGE + '/.MainActivity'


def run(*args):
    adb = [os.environ.get('ADB', 'adb'), '-H', os.environ.get('ADB_HOST', '127.0.0.1'),
           '-P', os.environ.get('ADB_PORT', '20738'), '-s', os.environ.get('ANDROID_SERIAL', 'emulator-5690')]
    return subprocess.check_output([*adb, *args], timeout=25, text=True).strip()


def shell(command):
    return run('shell', command)


def nodes():
    shell('uiautomator dump /data/local/tmp/issue-123.xml')
    xml = run('exec-out', 'cat', '/data/local/tmp/issue-123.xml')
    return [n.attrib for n in ET.fromstring(xml).iter('node')]


def lookup(key, value, tries=12, enabled=False):
    for _ in range(tries):
        for node in nodes():
            if (node.get(key) == value and node.get('bounds') != '[0,0][0,0]'
                    and (not enabled or node.get('enabled') == 'true')):
                return node
        time.sleep(.35)
    raise RuntimeError('Expected UI element not visible or enabled')


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', node['bounds']))
    shell(f'input tap {(x1 + x2) // 2} {(y1 + y2) // 2}')
    time.sleep(.3)


def enabled_send():
    ns = nodes()
    label = next((n for n in ns if n.get('text') == 'Send' and n.get('bounds') != '[0,0][0,0]'), None)
    if not label:
        return None
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', label['bounds']))
    x, y = (x1 + x2) // 2, (y1 + y2) // 2
    for node in ns:
        if node.get('class') != 'android.widget.Button' or node.get('enabled') != 'true':
            continue
        a, b, c, d = map(int, re.findall(r'\d+', node['bounds']))
        if a <= x < c and b <= y < d:
            return node
    return None


def fill(label, text, delete=False):
    tap(lookup('text', label))
    clear = 'input keycombination 113 29; ' if delete else ''
    shell(f"{clear}input text {shlex.quote(text.replace(' ', '%s'))}")
    shell('input keyevent KEYCODE_BACK')
    time.sleep(.4)


def evidence(path, stage, **checks):
    # Record only predicates, never raw dumps, host keys, addresses, or chat text.
    Path(path).write_text(json.dumps({'stage': stage, 'checks': checks}, indent=2) + '\n')


def resumed():
    dump = shell('dumpsys activity activities')
    lines = [line for line in dump.splitlines() if 'mResumedActivity:' in line or 'topResumedActivity=' in line]
    if not lines:
        raise RuntimeError('Could not determine resumed activity from dumpsys')
    return any(PACKAGE + '/' in line for line in lines)


def connect(args):
    for _ in range(3):
        buttons = [n for n in nodes() if n.get('text') == 'Save & Connect' and n.get('enabled') == 'true']
        if buttons:
            tap(buttons[0])
            break
        shell('input swipe 450 1580 450 650 450')
    else:
        raise RuntimeError('Save & Connect not enabled or visible')
    lookup('text', args.address, tries=30)
    lookup('text', 'Connected')
    lookup('text', 'Select a session')
    tap(lookup('text', args.address))
    lookup('text', args.address + ' (selected)')
    lookup('text', 'Message', tries=30)
    evidence(args.evidence, 'connect', connected=True, requested_session_selected=True, composer_visible=True)


def send(args):
    lookup('text', args.address + ' (selected)')
    fill('Message', args.marker)
    for _ in range(30):
        button = enabled_send()
        if button:
            tap(button)
            break
        time.sleep(.35)
    else:
        raise RuntimeError('Send was not enabled')
    # Do not wait for the reply: the caller can background while Pi is running.
    evidence(args.evidence, 'send', requested_session_selected=True, send_tapped=True)


def background(args):
    shell('input keyevent KEYCODE_HOME')
    for _ in range(20):
        if not resumed():
            evidence(args.evidence, 'background', kelpi_not_resumed=True)
            return
        time.sleep(.25)
    raise RuntimeError('Kelpi remained resumed after HOME')


def foreground(args, settled_control=False):
    shell('am start -n ' + COMPONENT)
    for _ in range(20):
        if resumed():
            break
        time.sleep(.25)
    else:
        raise RuntimeError('Kelpi did not resume')
    # Require the same selected session and reply together in one UI snapshot.
    for _ in range(args.tries):
        ns = nodes()
        visible = [n for n in ns if n.get('package') == PACKAGE and n.get('bounds') != '[0,0][0,0]']
        selected = any(n.get('text') == args.address + ' (selected)' for n in visible)
        replies = [n.get('text', '') for n in visible if n.get('class') != 'android.widget.EditText']
        reply = (replies.count(args.reply) == 1 if settled_control
                 else any(args.reply in text for text in replies))
        finished = any(n.get('text') == 'Response finished' for n in visible)
        if selected and reply and (finished or not settled_control):
            checks = dict(kelpi_resumed=True, requested_session_selected=True, reply_visible=True)
            if settled_control:
                checks['response_finished'] = True
            evidence(args.evidence, 'settled-control' if settled_control else 'foreground', **checks)
            return
        time.sleep(.5)
    raise RuntimeError('Selected session and expected reply were not visible together')


def settled_control(args):
    foreground(args, settled_control=True)


def snapshot(args):
    ns = nodes()
    visible = [n.get('text', '') for n in ns if n.get('package') == PACKAGE
               and n.get('bounds') != '[0,0][0,0]']
    checks = {'connected': 'Connected' in visible,
              'connecting': 'Connecting…' in visible,
              'reconnecting': 'Reconnecting…' in visible,
              'disconnected': 'Disconnected' in visible,
              'setup_controls_visible': any(text in visible for text in
                                            ('Host', 'Port', 'Username', 'SSH host public key', 'Save & Connect')),
              'session_list_visible': 'Select a session' in visible,
              'selected': args.address + ' (selected)' in visible,
              'reply_visible': any(args.reply in text for text in visible)}
    evidence(args.evidence, 'failure-snapshot', **checks)
    print(json.dumps(checks, sort_keys=True))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    def command(name):
        p = sub.add_parser(name)
        p.add_argument('--evidence', required=True, help='sanitized JSON output path')
        return p
    p = command('connect')
    p.add_argument('--address', required=True)
    p.set_defaults(func=connect)
    p = command('send')
    p.add_argument('--address', required=True)
    p.add_argument('--marker', required=True)
    p.set_defaults(func=send)
    p = command('background')
    p.set_defaults(func=background)
    p = command('snapshot')
    p.add_argument('--address', required=True)
    p.add_argument('--reply', required=True)
    p.set_defaults(func=snapshot)
    p = command('foreground')
    p.add_argument('--address', required=True)
    p.add_argument('--reply', required=True, help='distinct expected assistant reply text')
    p.add_argument('--tries', type=int, default=60)
    p.set_defaults(func=foreground)
    p = command('settled-control')
    p.add_argument('--address', required=True)
    p.add_argument('--reply', required=True, help='exact unique assistant reply text')
    p.add_argument('--tries', type=int, default=60)
    p.set_defaults(func=settled_control)
    args = parser.parse_args()
    args.func(args)


if __name__ == '__main__':
    main()
