"""Drive stale and refreshed ordinary Inbox rows and restore a saved draft."""
import json
import os
from pathlib import Path
import re
import secrets
import sys

import drive
import status_witness
from drive import adb, chat, draft, open_row, press, require, wait


def rows(alpha, beta):
    def check(s):
        drive.inbox(s)
        for name, expected in (('Alpha', alpha), ('Beta', beta)):
            address = drive.ADDRESSES[name]
            labels = [n.get('text') for n in s.button(address).iter() if n.get('text')]
            require(labels == [address, expected], f'{name} labels: {labels!r}, wanted {expected!r}')

    wait(check, f'Inbox Alpha={alpha!r}, Beta={beta!r}', 20)
    print(f'Inbox Alpha={alpha!r}, Beta={beta!r}', flush=True)


def type_text(field, text):
    status_witness.tap('Message field', field.attrib)
    adb.tap(field.attrib)
    adb.input_text(text)
    adb.shell('input keyevent KEYCODE_BACK')


def save_draft(name, marker):
    field = draft(name, '')
    status_witness.tap('Message field', field.attrib)
    adb.tap(field.attrib)
    widget = 'android.widget.EditText'
    adb.lookup('focused', 'true', widget=widget)
    adb.input_text(marker)
    require(adb.lookup('focused', 'true', widget=widget).get('text') == marker,
            f'{name} composer did not receive the exact fixture draft')
    adb.shell("if dumpsys input_method | grep -q 'mInputShown=true'; then input keyevent KEYCODE_BACK; fi")
    draft(name, marker)


def status_labels(snapshot):
    capabilities = [row['activitySupported'] for row in snapshot['pi']]
    require(capabilities in ([True, True], [False, False]), 'expected both Pi agents to use the same bridge')
    return ('Idle', 'Done') if capabilities[0] else ('Unknown', 'Unknown')


def get_action(action, background):
    if action == 'get-prepare':
        drive.connect()
        rows(background, background)
        open_row('Alpha')
        marker = 'Get Alpha only ' + secrets.token_hex(6) + ' end'
        save_draft('Alpha', marker)
        Path('get-draft').write_text(marker)
        pid = drive.pid()
        require(pid.isdecimal(), 'missing unique Android PID')
        Path('old-pid').write_text(pid)
        return

    drive.same_android_process()
    marker = Path('get-draft').read_text()

    def unchanged(s):
        require(drive.field_value(chat(s, 'Alpha')) == marker, 'Alpha draft changed')
        s.one('Draft saved')

    if action == 'get-held':
        unchanged(drive.screen())
        status_witness.write('same-draft-during-hold')
        print('Alpha route and exact saved draft observed while the background reply is held', flush=True)
    elif action in ('get-unavailable', 'get-still-unavailable'):
        check = lambda s: unavailable(s, marker)
        if action == 'get-unavailable':
            wait(check, 'selected Alpha route unavailable after injection', 15)
        else:
            check(drive.screen())
        print(f'{action}: selected Alpha route unavailable with no composer or Send', flush=True)
    elif action == 'get-open':
        wait(unchanged, 'same Alpha route and exact draft without navigation', 12)
        print('Alpha route and exact draft recovered without navigation or reconnect', flush=True)
    elif action in ('get-reselect-baseline', 'get-reselect-fixed'):
        context = (lambda s: unavailable(s, marker)) if action.endswith('baseline') else unchanged
        press(drive.BACK, context)
        rows(background, background)
        open_row('Alpha')
        draft('Alpha', marker)
    else:
        raise ValueError(action)


def history_action(action):
    markers = {name: f'Saved {name} only' for name in ('Alpha', 'Beta')}

    def check(s, name, with_draft):
        field = chat(s, name)
        s.one(f'Retained {name} only')
        other = 'Beta' if name == 'Alpha' else 'Alpha'
        require(not any(n.get('text') == f'Retained {other} only' for n in s.nodes), 'other Pi history leaked')
        require(drive.field_value(field) == (markers[name] if with_draft else ''), f'{name} draft mismatch')
        if with_draft:
            s.one('Draft saved')

    if action == 'history-prepare':
        drive.connect()
        rows('Idle', 'Idle')
        Path('old-pid').write_text(drive.pid())
        for name in markers:
            open_row(name)
            wait(lambda s: check(s, name, False), f'{name} retained history')
            save_draft(name, markers[name])
            drive.back(name)
    elif action == 'history-switch':
        drive.same_android_process()
        for name in ('Alpha', 'Beta', 'Alpha'):
            rows('Needs you', 'Idle')
            open_row(name)
            wait(lambda s: check(s, name, True), f'{name} own history and saved draft')
            print(f'{name} owns the visible history and draft after Inbox selection', flush=True)
            drive.back(name)
    else:
        raise ValueError(action)


def unavailable(s, marker):
    drive.saved(s, 'Connected')
    s.button(drive.BACK)
    s.one('This agent is no longer available.')
    require(not any(n.get('class') == 'android.widget.EditText' or n.get('text') in ('Send', marker)
                    or n.get('content-desc') == 'Send' for n in s.nodes), 'unavailable route exposes a composer or Send')


def main(action, *args):
    drive.init()
    status_witness.attach(action)
    live_activity = bool(os.environ.get('LIVE_ACTIVITY'))
    background, settled = status_labels(json.loads(Path('baseline.json').read_text()))
    if live_activity:
        require(background == 'Idle', '--activity requires a bridge with activity support')
    if action.startswith('get-'):
        get_action(action, background)
    elif action.startswith('history-'):
        require(background == 'Idle', '--history-activity requires a bridge with activity support')
        history_action(action)
    elif action == 'idle-connect':
        drive.connect()
        rows('Idle', 'Idle')
    elif action in ('needs-input', 'idle'):
        rows('Needs you' if action == 'needs-input' else 'Idle', 'Idle')
    elif action == 'send':
        prompt, = args
        require(re.fullmatch(r'w01control\d+', prompt), 'expected a synthetic control marker')
        if not live_activity:
            drive.connect()
        open_row('Alpha')
        type_text(draft('Alpha', ''), prompt)

        def send(s):
            require(drive.field_value(chat(s, 'Alpha')) == prompt, 'unexpected prompt')
            return s.button('Send')

        target = wait(send, 'only allowed Send').attrib
        status_witness.tap('Send', target)
        adb.tap(target)
        # Keep the route open until the intended send is observable; don't hide a refusal.
        press(drive.BACK, lambda s: chat(s, 'Alpha', 'Receiving…'))
        rows('Working', background)
        Path('old-pid').write_text(drive.pid())
    elif action in ('stale', 'working'):
        drive.same_android_process()
        stale = 'Unknown · Stale snapshot'
        rows(stale, stale) if action == 'stale' else rows('Working', background)
    elif action in ('done', 'draft'):
        prompt, = args
        drive.same_android_process()
        rows(settled, background)
        open_row('Alpha')

        def finished(s):
            field = chat(s, 'Alpha', 'Response finished')
            s.one('W01 reply ' + prompt)
            require(drive.field_value(field) == '', 'sent prompt remained in composer')
            return field

        field = wait(finished, 'Alpha completed reply')
        if action == 'done':
            return

        marker = 'Saved Alpha only ' + secrets.token_hex(6) + ' end'
        type_text(field, marker)
        draft('Alpha', marker, 'Response finished')
        press(drive.BACK, lambda s: chat(s, 'Alpha', 'Response finished'))
        rows(settled, background)
        open_row('Alpha')
        draft('Alpha', marker, 'Response finished')
        print('DRAFT RESTORE OBSERVED: explicit Alpha Inbox selection restored the full saved draft', flush=True)
        press(drive.BACK, lambda s: chat(s, 'Alpha', 'Response finished'))
        rows(settled, background)
        open_row('Beta')
        draft('Beta', '')
        drive.same_android_process()
    else:
        raise ValueError(action)


if __name__ == '__main__':
    main(*sys.argv[1:])
