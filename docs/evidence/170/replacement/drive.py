"""Observe the ordinary Inbox during a normal same-terminal Pi replacement."""
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import time
from xml.etree import ElementTree as ET

import setup_ui as adb

PKG = 'jp.ydog.kelpi'
BACK = 'Back to Inbox'
BROWSER = 'Back to spaces and terminals'
on_screen = None
on_tap = None


def require(condition, reason):
    if not condition:
        raise RuntimeError(reason)


class Screen:
    def __init__(self, xml):
        root = ET.fromstring(xml)
        self.parent = {child: node for node in root.iter() for child in node}
        self.nodes = [n for n in root.iter('node') if n.get('package') == PKG
                      and n.get('visible-to-user', 'true') == 'true'
                      and n.get('bounds') != '[0,0][0,0]']

    def one(self, label):
        matches = [n for n in self.nodes if n.get('text') == label]
        require(len(matches) == 1, f'need one exact visible {label!r}; found {len(matches)}')
        return matches[0]

    def button(self, label):
        node = self.one(label)
        while node.get('clickable') != 'true' and node in self.parent:
            node = self.parent[node]
        require(node in self.nodes and node.get('clickable') == 'true'
                and node.get('enabled') == 'true', f'not actionable: {label!r}')
        return node

    def composer(self):
        fields = [n for n in self.nodes if n.get('class') == 'android.widget.EditText'
                  and n.get('enabled') == 'true']
        require(len(fields) == 1, f'expected one enabled editable message field; got {len(fields)}')
        field = fields[0]
        require(any(n.get('text') == 'Message' for n in field.iter())
                or field.get('hint') == 'Message', 'editable field is not the Message composer')
        return field


def screen():
    began = time.time_ns() if on_screen else None
    adb.shell('rm -f /data/local/tmp/inbox.xml && uiautomator dump /data/local/tmp/inbox.xml')
    sample = Screen(adb.run('exec-out', 'cat', '/data/local/tmp/inbox.xml'))
    if on_screen:
        on_screen(sample, began)
    return sample


def wait(check, label, seconds=40):
    deadline = time.monotonic() + seconds
    last = 'no sample'
    view = None
    while time.monotonic() < deadline:
        try:
            view = screen()
            return check(view)
        except (RuntimeError, ET.ParseError, subprocess.SubprocessError) as exc:
            last = str(exc)
        time.sleep(.3)
    if view:
        labels = [n.get('text') for n in view.nodes if n.get('text')
                  and not n.get('text').startswith(('ssh-', 'Host fingerprint:'))
                  and len(n.get('text')) < 80]
        print(f'Last ordinary app labels: {labels}', flush=True)
    raise RuntimeError(f'{label}: {last}')


def saved(s, status):
    for label in ('Saved host', 'w01@127.0.0.1:22222', 'Host fingerprint: ' + PIN, status):
        s.one(label)


def press(label, context=lambda s: None):
    # Explicit label allowlist: no Send, IME submit, retry, or terminal controls.
    require(label in {'Inbox', BACK, 'Save & Connect', 'Connect', *ADDRESSES.values()},
            'button outside replay allowlist')

    def target(s):
        context(s)
        return s.button(label)

    node = wait(target, f'press {label}')
    if on_tap:
        on_tap(label, node.attrib)
    adb.tap(node.attrib)


def inbox(s):
    saved(s, 'Connected')
    s.one('Inbox')
    s.button(BROWSER)
    a, b = [s.button(addr) for addr in ADDRESSES.values()]
    require(a is not b, 'Alpha and Beta resolve to the same Inbox row')


def chat(s, name, phase='Ready to send'):
    saved(s, 'Connected')
    s.button(BACK)
    s.one('Chat')
    s.one(ADDRESSES[name])
    s.one(phase)
    other = next(addr for agent, addr in ADDRESSES.items() if name != agent)
    require(not any(n.get('text') == other for n in s.nodes), 'other terminal visible in selected chat')
    return s.composer()


def field_value(field):
    value = field.get('text')
    require(value is not None, 'composer did not expose a value')
    return '' if value == 'Message' else value


def draft(name, expected, phase='Ready to send'):
    def check(s):
        field = chat(s, name, phase)
        value = field_value(field)
        require(value == expected, f'{name} full editable value mismatched: {value!r} != {expected!r}')
        if expected:
            s.one('Draft saved')
        return field

    field = wait(check, f'{name} ({ADDRESSES[name]}) composer')
    print(f'{name} row {ADDRESSES[name]} -> chat {ADDRESSES[name]}: exact editable value {expected!r}', flush=True)
    return field


def enter_inbox():
    press('Inbox', lambda s: saved(s, 'Connected'))
    def rows(s):
        inbox(s)
        return {name: [n.get('text') for n in s.button(address).iter()
                       if n.get('text') in ('Unknown', 'Idle', 'Working', 'Done', 'Needs you')]
                for name, address in ADDRESSES.items()}

    statuses = wait(rows, 'ordinary Inbox with two distinct actionable Core rows')
    print(f'Ordinary Inbox rows verified: {ADDRESSES}; row statuses: {statuses}', flush=True)


def row_status(s, name, status, unread=False):
    row = s.button(ADDRESSES[name])
    texts = [n.get('text') for n in row.iter()]
    require(status in texts, f'{name} is not {status}')
    require(('Unread' in texts) == unread, f'{name} unread badge mismatch')


def open_actions(s, name):
    def vertical_bounds(node):
        _, top, _, bottom = map(int, re.findall(r'\d+', node.get('bounds')))
        return top, bottom

    top, bottom = vertical_bounds(s.button(ADDRESSES[name]))
    matches = []
    for node in s.nodes:
        if node.get('text') == 'Actions':
            action_top, action_bottom = vertical_bounds(node)
            if 2 * top <= action_top + action_bottom <= 2 * bottom:
                matches.append(node)
    require(len(matches) == 1, f'expected one Actions control on the {name} row')
    adb.tap(matches[0].attrib)


def check_metadata(s, status, pinned=False, unread=False):
    inbox(s)
    row_status(s, 'Alpha', status, unread)
    row_status(s, 'Beta', 'Idle')
    require(('Pinned' in labels(s)) == pinned, 'unexpected Pinned section')


def open_row(name):
    press(ADDRESSES[name], inbox)


def back(name):
    press(BACK, lambda s: chat(s, name))
    wait(inbox, 'return to ordinary Inbox')


def pid():
    return adb.shell(f'pidof {PKG} || true')


def same_android_process():
    original = Path('old-pid').read_text()
    require(pid() == original, 'Android process changed')
    return original


def no_composer(s):
    visible = [n for n in s.nodes if n.get('class') == 'android.widget.EditText' or
               n.get('text') == 'Send' or n.get('content-desc') == 'Send']
    require(not visible, 'an editable field or Send is visible')
    token = Path('draft-token').read_text()
    require(all(token not in n.get('text', '') and token not in n.get('content-desc', '') for n in s.nodes),
            'old draft shown outside its original chat')


def unavailable(s):
    saved(s, 'Connected')
    s.button(BACK)
    s.one('This agent is no longer available.')
    no_composer(s)


def inbox_without_open_chat(s):
    inbox(s)
    no_composer(s)
    require(not any(n.get('text') in {BACK, 'Chat'} for n in s.nodes), 'chat opened without tapping a row')


def labels(s):
    return [n.get('text') for n in s.nodes if n.get('text') and
            not n.get('text').startswith(('ssh-', 'Host fingerprint:'))]


def observe_for(check, seconds):
    deadline = time.monotonic() + seconds
    count = 0
    last = None
    while True:
        last = screen()
        check(last)
        count += 1
        if time.monotonic() >= deadline:
            return count, labels(last)
        time.sleep(.4)


def connect():
    for _ in range(3):
        if any(n.get('text') == 'Save & Connect' for n in screen().nodes):
            break
        adb.shell('input swipe 450 1580 450 650 450')
    press('Save & Connect')
    enter_inbox()


def main(action):
    if action == 'setup':
        adb.setup()
        return
    metadata = os.environ.get('MODE') == 'metadata'
    if action == 'metadata-pin':
        connect()
        def initial(s):
            check_metadata(s, 'Idle')
            return s

        view = wait(initial, 'both agents Idle and read')
        open_actions(view, 'Alpha')
        # Tap the label, not the containing popup semantics node.
        adb.tap(wait(lambda s: s.one('Pin'), 'Alpha pin action').attrib)
        wait(lambda s: check_metadata(s, 'Idle', pinned=True), 'original agent pinned')
    elif action == 'metadata-unread':
        wait(lambda s: check_metadata(s, 'Needs you', pinned=True, unread=True), 'original pinned and unread')
        print('Original Alpha is pinned and unread after a real Pi confirmation; Beta stays read', flush=True)
    elif action == 'write':
        if metadata:
            wait(lambda s: check_metadata(s, 'Idle', pinned=True, unread=True), 'unread survives dismissing the dialog')
        else:
            connect()
        open_row('Alpha')
        token = secrets.token_hex(5)
        text = f'Old chat only {token} end'
        adb.tap(draft('Alpha', '').attrib)
        adb.input_text(text)
        adb.shell('input keyevent KEYCODE_BACK')
        draft('Alpha', text)
        android_pid = pid()
        require(android_pid.isdecimal(), 'missing unique Android PID')
        Path('draft-token').write_text(token)
        Path('old-pid').write_text(android_pid)
        print(f'Android PID {android_pid}; stayed on original Inbox agent route with Draft saved', flush=True)
    elif action == 'removed':
        same_android_process()
        def check(s):
            unavailable(s)
            return labels(s)
        print(f'Original exited, still on old route: {wait(check, "unavailable after Pi exits", 70)}; no composer or Send', flush=True)
    elif action == 'metadata-omitted':
        same_android_process()
        press(BACK, unavailable)

        def omitted(s):
            saved(s, 'Connected')
            s.button(BROWSER)
            row_status(s, 'Beta', 'Idle')
            require(not set(labels(s)) & {ADDRESSES['Alpha'], 'Pinned', 'Unread'}, 'old Inbox row or badges remain')
            no_composer(s)

        wait(omitted, 'original row omitted after Pi exit', 70)
        print('After original Pi exit, Inbox has only Beta and no Pinned section or Unread badge', flush=True)
    elif action == 'replacement':
        print(f'Android PID {same_android_process()} unchanged', flush=True)
        if not metadata:
            count, sample = observe_for(unavailable, 12)
            print(f'Replacement live: old route remained unavailable in {count} samples over >=12 s: {sample}; no composer or Send', flush=True)
            press(BACK, unavailable)

        def replacement_inbox(s):
            inbox_without_open_chat(s)
            if metadata:
                check_metadata(s, 'Idle')

        wait(replacement_inbox, 'refreshed Inbox action for same terminal', 70)
        count, sample = observe_for(replacement_inbox, 6)
        print(f'Refreshed Inbox stayed on the list in {count} samples over >=6 s: {sample}', flush=True)
        print(f'Explicitly tapping replacement row {ADDRESSES["Alpha"]}', flush=True)
        press(ADDRESSES['Alpha'], replacement_inbox)
        draft('Alpha', '')
        same_android_process()
    else:
        raise ValueError(action)


def init():
    global ADDRESSES, PIN
    ADDRESSES = {e['name']: e['terminal'] for e in json.loads(Path('fixture.json').read_text())}
    require(list(ADDRESSES) == ['Alpha', 'Beta'] and len(set(ADDRESSES.values())) == 2
            and all(re.fullmatch(r't\d+[a-z]*', address) for address in ADDRESSES.values()),
            'fixture terminal mapping not usable')
    PIN = subprocess.check_output(['ssh-keygen', '-lf', 'server.pub'], text=True).split()[1]


if __name__ == '__main__':
    init()
    main(sys.argv[1])
