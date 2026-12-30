#!/usr/bin/env python3
"""Provision the disposable direct-SSH host from a disposable scratch directory."""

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


def run(*args):
    return subprocess.check_output([*ADB, *args], timeout=25, text=True).strip()


def shell(command):
    return run('shell', command)


def nodes():
    shell('rm -f /data/local/tmp/w01.xml && uiautomator dump /data/local/tmp/w01.xml')
    xml = run('exec-out', 'cat', '/data/local/tmp/w01.xml')
    return [node.attrib for node in ET.fromstring(xml).iter('node')]


def find(ns, key, value, enabled=None, widget=None):
    return next((n for n in ns if n.get(key) == value
                 and n.get('bounds') != '[0,0][0,0]'
                 and (widget is None or n.get('class') == widget)
                 and (enabled is None or n.get('enabled') == str(enabled).lower())), None)


def lookup(key, value, tries=12, enabled=None, widget=None):
    for _ in range(tries):
        node = find(nodes(), key, value, enabled, widget)
        if node:
            return node
        time.sleep(.35)
    raise RuntimeError(f'No visible node {key}={value!r}, enabled={enabled}')


def center(node):
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', node['bounds']))
    if x2 <= x1 or y2 <= y1:
        raise RuntimeError(f'Invalid bounds: {node["bounds"]}')
    return [(x1 + x2) // 2, (y1 + y2) // 2]


def tap(node):
    x, y = center(node)
    shell(f'input tap {x} {y}')
    time.sleep(.3)


def input_text(text):
    if not re.fullmatch(r'[A-Za-z0-9 _.-]+', text):
        raise ValueError('Text must contain only ASCII letters, digits, spaces, _, . or -')
    commands = [f"input text {shlex.quote('%s' if char == ' ' else char)}; sleep .1" for char in text]
    shell('; '.join(commands))


def fill(label, text):
    tap(lookup('text', label))
    widget = 'android.widget.EditText'
    lookup('focused', 'true', widget=widget)
    for offset in range(0, len(text), 32):
        chunk = text[offset:offset + 32].replace(' ', '%s')
        shell(f"input text {shlex.quote(chunk)}")
        if offset + 32 < len(text):
            time.sleep(.15)
    if lookup('focused', 'true', widget=widget).get('text') != text:
        raise RuntimeError(f'{label} did not contain its exact fixture value')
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


def setup():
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
