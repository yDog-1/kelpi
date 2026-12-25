#!/usr/bin/env python3
"""Drive the fixture on an already-running private emulator.

Usage: python3 scripts/s03-chat-smoke.py /path/to/adb SERVER_PORT emulator-NNNN
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from uuid import uuid4

if len(sys.argv) != 4:
    sys.exit(__doc__)
adb, port, serial = sys.argv[1:]
apk = 'app/build/outputs/apk/fixture/app-fixture.apk'
if not re.fullmatch(r'emulator-[0-9]{4}', serial):
    sys.exit('Specify an emulator-NNNN serial for a private emulator.')
if not re.fullmatch(r'[0-9]{1,5}', port) or not 1 <= int(port) <= 65535 or int(port) == 5037:
    sys.exit('Specify a private local ADB server port other than 5037.')
base = [adb, '-H', '127.0.0.1', '-P', str(int(port)), '-s', serial]
package = 'jp.ydog.kelpi.fixture'
editor = 'android.widget.EditText'
rejected = 'Debug rejection'
stale = 'Session changed. Your message was not sent.'
dump = f'/data/local/tmp/kelpi-s03-{uuid4().hex}.xml'


def run(*args):
    return subprocess.check_output(base + list(args), text=True)


def tree():
    run('shell', 'uiautomator', 'dump', dump)
    root = ET.fromstring(run('shell', 'cat', dump))
    packages = {node.get('package') for node in root.iter('node')}
    assert package in packages, f'Expected Kelpi in foreground, found {sorted(packages)}'
    return root


def bounds(node):
    return tuple(map(int, re.findall(r'\d+', node.get('bounds'))))


def scroll_chat(root):
    viewport = root.find('.//node[@class="android.widget.ScrollView"][@scrollable="true"]')
    if viewport is None:
        return
    left, top, right, bottom = bounds(viewport)
    x = str(left + (right - left) // 25)
    quarter = (bottom - top) // 4
    run('shell', 'input', 'swipe', x, str(bottom - quarter), x, str(top + quarter), '300')


def find(key, value, *, reveal=False, button_enabled=None, **attributes):
    deadline = time.monotonic() + 10
    while True:
        root = tree()
        parents = {child: parent for parent in root.iter('node') for child in parent}
        for node in root.iter('node'):
            if node.get(key) != value or any(node.get(k) != v for k, v in attributes.items()):
                continue
            if button_enabled is None:
                return node
            button = parents[node]
            if button.get('clickable') == 'true' and button.get('enabled') == button_enabled:
                return button
        if time.monotonic() >= deadline:
            visible = [(n.get('text'), n.get('bounds')) for n in root.iter('node') if n.get('text')]
            raise AssertionError(f'{key}={value!r}, {attributes}, button enabled={button_enabled} not found; visible: {visible}')
        if reveal:
            scroll_chat(root)
            reveal = False


def tap(key, value, **options):
    x1, y1, x2, y2 = bounds(find(key, value, **options))
    run('shell', 'input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))


def tap_send(*, enabled='true'):
    tap('text', 'Send', reveal=True, button_enabled=enabled)


def ime_visible():
    windows = run('shell', 'dumpsys', 'window', 'displays')
    return bool(re.search(r'^\s*InsetsSource .* type=ime .* visible=true\b', windows, re.M))


def text(value):
    tap('class', editor, reveal=True)
    find('class', editor, focused='true')
    run('shell', 'input', 'keycombination', 'KEYCODE_CTRL_LEFT', 'KEYCODE_A')
    if value:
        run('shell', 'input', 'text', value)
    else:
        run('shell', 'input', 'keyevent', 'KEYCODE_DEL')
    expect_draft(value)
    if ime_visible():
        run('shell', 'input', 'keyevent', 'KEYCODE_BACK')
        deadline = time.monotonic() + 5
        while ime_visible():
            assert time.monotonic() < deadline, 'Keyboard did not close'
            time.sleep(0.1)


def expect_draft(expected):
    find('class', editor, reveal=True, text=expected)


def absent(value):
    assert all(n.get('text') != value for n in tree().iter('node')), value


def smoke():
    run('shell', 'am', 'start', '-W', '-n', f'{package}/jp.ydog.kelpi.chat.ChatDriverActivity')
    find('text', 'Terminal actions are simulated; no remote interaction.')
    tap('text', 'debug:terminal-only')
    find('text', 'Chat is unavailable for this session. Use the terminal.')
    tap('text', 'Open terminal')
    find('text', 'Terminal requested')
    tap('text', 'debug:chat')
    tap('text', 'Hold')
    text('hello')
    tap_send()
    find('text', 'Sending…')
    tap('text', 'Release')
    find('text', 'Sent. Waiting for response…')
    find('text', 'Kelpi: Sent. Waiting for response…')
    absent('Kelpi: Receiving…')
    tap('text', 'Stream')
    find('text', 'Receiving…')
    find('text', 'Kelpi: Receiving…')
    find('text', 'Streaming response')
    print('PASS chat and terminal row wait for the first response text', flush=True)
    tap('text', 'debug:other')
    find('text', 'Ready to send')
    absent('Streaming response')
    tap('text', 'debug:chat')
    find('text', 'Streaming response')
    tap('text', 'Settle')
    find('text', 'Settled response')

    tap('text', 'Reject')
    text('reject-me')
    tap_send()
    find('text', rejected)
    expect_draft('reject-me')

    tap('text', 'Stale')
    text('stale-prompt')
    tap_send()
    find('text', stale)
    expect_draft('stale-prompt')

    tap('text', 'Reject')
    tap('text', 'Hold')
    text('first-draft')
    tap_send()
    find('text', 'Sending…')
    text('new-draft')
    tap('text', 'Release')
    find('text', rejected)
    expect_draft('new-draft')

    for outcome, message in (('Reject', rejected), ('Stale', stale)):
        tap('text', outcome)
        tap('text', 'Hold')
        text('draft-to-clear')
        tap_send()
        find('text', 'Sending…')
        text('edited')
        text('')
        find('text', 'Sending…')
        tap('text', 'Release')
        find('text', message)
        expect_draft('')
        print(f'PASS blank edited draft survives {outcome.lower()}', flush=True)

    tap('text', 'Unknown')
    text('unconfirmed-prompt')
    tap_send()
    unknown = 'Send outcome unknown. It may have been received; it will not be resent automatically.'
    find('text', unknown)
    tap('text', 'debug:other')
    absent(unknown)
    tap('text', 'debug:chat')
    find('text', unknown)
    expect_draft('unconfirmed-prompt')
    tap('text', 'Hold')
    tap_send(enabled='false')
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
