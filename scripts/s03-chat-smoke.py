#!/usr/bin/env python3
"""Drive the debug fixture on an already-running private emulator.

Usage: python3 scripts/s03-chat-smoke.py /path/to/adb SERVER_PORT emulator-NNNN KELPI_DEBUG_APK
"""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from uuid import uuid4

if len(sys.argv) != 5:
    sys.exit(__doc__)
adb, port, serial, apk = sys.argv[1:]
if not re.fullmatch(r'emulator-[0-9]{4}', serial):
    sys.exit('Specify an emulator-NNNN serial for a private emulator.')
if not re.fullmatch(r'[0-9]{1,5}', port) or not 1 <= int(port) <= 65535 or int(port) == 5037:
    sys.exit('Specify a private local ADB server port other than 5037.')
base = [adb, '-H', '127.0.0.1', '-P', str(int(port)), '-s', serial]
package = 'jp.ydog.kelpi'
dump = f'/data/local/tmp/kelpi-s03-{uuid4().hex}.xml'


def run(*args):
    return subprocess.check_output(base + list(args), text=True)


def tree():
    run('shell', 'uiautomator', 'dump', dump)
    return ET.fromstring(run('shell', 'cat', dump))


def find(key, value):
    root = tree()
    nodes = [n for n in root.iter('node') if n.get(key) == value]
    if not nodes:
        raise AssertionError(f'{key}={value!r} not found; visible: {[n.get("text") for n in root.iter("node") if n.get("text")]}')
    return nodes[0]


def tap(key, value):
    node = find(key, value)
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', node.get('bounds')))
    run('shell', 'input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))


def text(value):
    tap('class', 'android.widget.EditText')
    run('shell', 'input', 'keycombination', 'KEYCODE_CTRL_LEFT', 'KEYCODE_A')
    run('shell', 'input', 'text', value)
    run('shell', 'input', 'keyevent', 'KEYCODE_BACK')


def expect_draft(expected):
    actual = find('class', 'android.widget.EditText').get('text')
    assert actual == expected, f'Expected draft {expected!r}, got {actual!r}'


def absent(value):
    assert all(n.get('text') != value for n in tree().iter('node')), value


def smoke():
    run('shell', 'am', 'start', '-W', '-n', f'{package}/.chat.ChatDriverActivity')
    tap('text', 'debug:terminal-only')
    find('text', 'Chat is unavailable for this session. Use the terminal.')
    tap('text', 'Open terminal')
    find('text', 'Terminal requested')
    tap('text', 'debug:chat')
    tap('text', 'Hold')
    text('hello')
    tap('text', 'Send')
    find('text', 'Sending…')
    tap('text', 'Release')
    find('text', 'Receiving…')
    tap('text', 'Stream')
    find('text', 'Streaming response')
    tap('text', 'debug:other')
    find('text', 'Ready to send')
    absent('Streaming response')
    tap('text', 'debug:chat')
    find('text', 'Streaming response')
    tap('text', 'Settle')
    find('text', 'Settled response')

    tap('text', 'Reject')
    text('reject-me')
    tap('text', 'Send')
    find('text', 'Debug rejection')
    expect_draft('reject-me')

    tap('text', 'Stale')
    text('stale-prompt')
    tap('text', 'Send')
    find('text', 'Session changed. Refresh before sending again.')
    expect_draft('stale-prompt')

    tap('text', 'Reject')
    tap('text', 'Hold')
    text('first-draft')
    tap('text', 'Send')
    find('text', 'Sending…')
    text('new-draft')
    tap('text', 'Release')
    find('text', 'Debug rejection')
    expect_draft('new-draft')

    tap('text', 'Unknown')
    text('unconfirmed-prompt')
    tap('text', 'Send')
    unknown = 'Send outcome unknown. It may have been received; it will not be resent automatically.'
    find('text', unknown)
    tap('text', 'debug:other')
    absent(unknown)
    tap('text', 'debug:chat')
    find('text', unknown)
    expect_draft('')
    tap('text', 'Hold')
    tap('text', 'Send')
    find('text', unknown)
    tap('text', 'Release')
    tap('text', 'Interrupt')
    find('text', 'Response interrupted.')
    find('text', 'Interrupted response')


if run('shell', 'getprop', 'ro.kernel.qemu').strip() != '1':
    sys.exit(f'{serial} is not an Android emulator.')
if f'package:{package}' in run('shell', 'pm', 'list', 'packages', '-u', package).splitlines():
    sys.exit(f'Kelpi is already installed on {serial}. Use a clean private emulator.')
run('install', '-R', '--pkg', package, apk)
try:
    smoke()
finally:
    try:
        run('shell', 'rm', '-f', dump)
    finally:
        run('uninstall', package)
print('PASS terminal fallback, sending, streaming, selection isolation, settlement, draft recovery, unknown and interruption')
