#!/usr/bin/env python3
"""Drive the debug fixture on an already-running private emulator.

Usage: python3 scripts/s03-chat-smoke.py /path/to/adb SERVER_PORT SERIAL APK
"""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

adb, port, serial, apk = sys.argv[1:]
base = [adb, '-P', port, '-s', serial]


def run(*args):
    return subprocess.check_output(base + list(args), text=True)


def tree():
    run('shell', 'uiautomator', 'dump', '/sdcard/s03.xml')
    return ET.fromstring(run('shell', 'cat', '/sdcard/s03.xml'))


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
    run('shell', 'input', 'text', value)
    run('shell', 'input', 'keyevent', 'KEYCODE_BACK')


def absent(value):
    assert all(n.get('text') != value for n in tree().iter('node')), value


run('install', '-r', apk)
run('shell', 'am', 'force-stop', 'jp.ydog.kelpi')
run('shell', 'am', 'start', '-W', '-n', 'jp.ydog.kelpi/.chat.ChatDriverActivity')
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
text('reject')
tap('text', 'Send')
find('text', 'Send failed.')
find('text', 'Debug rejection')
tap('text', 'Unknown')
text('unknown')
tap('text', 'Send')
find('text', 'Send outcome unknown. It may have been received; it will not be resent automatically.')
tap('text', 'debug:other')
absent('Send outcome unknown. It may have been received; it will not be resent automatically.')
tap('text', 'debug:chat')
find('text', 'Send outcome unknown. It may have been received; it will not be resent automatically.')
tap('text', 'Interrupt')
find('text', 'Response interrupted.')
find('text', 'Interrupted response')
print('PASS terminal fallback, sending, streaming, selection isolation, settlement, rejection, unknown and interruption')
