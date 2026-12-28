"""Exercise Inbox controls on a clean, isolated API 36 fixture installation."""

import argparse
import re
import subprocess
import xml.etree.ElementTree as ET


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--adb', default='adb')
parser.add_argument('--port', required=True)
parser.add_argument('--serial', required=True, choices=['emulator-5554'])
args = parser.parse_args()
adb = [args.adb, '-P', args.port, '-s', args.serial]
package = 'jp.ydog.kelpi.fixture'
activity = f'{package}/jp.ydog.kelpi.inbox.InboxFixtureActivity'


def command(*args):
    return subprocess.check_output([*adb, *args], text=True, timeout=20)


def launch():
    command('shell', 'am', 'start', '-n', activity, '--ez', 'metadata', 'true')


def nodes():
    dump = command('exec-out', 'uiautomator', 'dump', '/dev/tty')
    root = ET.fromstring(dump.partition('</hierarchy>')[0] + '</hierarchy>')
    return [node for node in root.iter('node') if node.get('text')]


def tap(label, index=0):
    node = [node for node in nodes() if node.get('text') == label][index]
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', node.get('bounds')))
    command('shell', 'input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))


def expect(*expected):
    # Keep the names, status, and badges in visual order; omit buttons and the Inbox title.
    labels = {'Agent', 'Renamed', 'Needs you', 'Done', 'Working', 'Idle', 'Unknown', 'Pinned', 'Unread'}
    actual = [node.get('text') for node in nodes() if node.get('text') in labels]
    assert actual == list(expected), (actual, expected)
    print(' > '.join(actual), flush=True)


launch()
expect('Working', 'Agent', 'Working', 'Idle', 'Agent', 'Idle')
tap('Finish first and alert second')
expect('Needs you', 'Agent', 'Needs you', 'Unread', 'Done', 'Agent', 'Done', 'Unread')
tap('Actions', 1)
tap('Pin')
expect('Pinned', 'Agent', 'Done', 'Unread', 'Needs you', 'Agent', 'Needs you', 'Unread')
tap('Actions')
tap('Mark read')
expect('Pinned', 'Agent', 'Done', 'Needs you', 'Agent', 'Needs you', 'Unread')
tap('Actions')
tap('Unpin')
expect('Needs you', 'Agent', 'Needs you', 'Unread', 'Done', 'Agent', 'Done')
tap('Actions', 1)
tap('Pin')
tap('Rename first')
expect('Pinned', 'Renamed', 'Done', 'Needs you', 'Agent', 'Needs you', 'Unread')
tap('Reconnect')
expect('Pinned', 'Renamed', 'Unknown', 'Unknown', 'Agent', 'Unknown', 'Unread')
tap('Restore activity')
expect('Pinned', 'Renamed', 'Done', 'Needs you', 'Agent', 'Needs you', 'Unread')
tap('Remove first')
expect('Needs you', 'Agent', 'Needs you', 'Unread')
tap('Replace first')
expect('Needs you', 'Agent', 'Needs you', 'Unread', 'Done', 'Agent', 'Done')
command('shell', 'am', 'force-stop', package)
launch()
expect('Pinned', 'Agent', 'Working', 'Idle', 'Agent', 'Idle', 'Unread')
print('PASS: Inbox metadata fixture', flush=True)
