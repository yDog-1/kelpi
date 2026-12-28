"""Check real terminal removal using the ordinary APK's browser and Inbox."""
import sys
from pathlib import Path
import secrets

import drive as ui

FLAT = 'All terminals'
SPACE = 'W01-Alpha'
DRAFT = Path('beta-draft')


def tap(label, context):
    def target(screen):
        context(screen)
        return screen.button(label)
    ui.adb.tap(ui.wait(target, f'tap {label}').attrib)


def browser(screen, scope, alpha_present):
    ui.saved(screen, 'Connected')
    screen.one('Select a session')
    screen.button(ui.ADDRESSES['Beta'])
    alpha = ui.ADDRESSES['Alpha']
    if alpha_present:
        screen.button(alpha)
    else:
        ui.require(not any(n.get('text') in {alpha, f'{alpha} (selected)'} for n in screen.nodes),
                   f'Alpha still visible in {scope}')
    ui.require(not any(n.get('text') in {'Terminal list not yet verified.', 'Terminal list may be out of date.'}
                       for n in screen.nodes), 'browser inventory is not current')
    return scope_selector(screen, scope)


def scope_selector(screen, scope):
    selectors = [n for n in screen.nodes if n.get('content-desc') == f'Space: {scope}']
    ui.require(len(selectors) == 1, f'wrong or missing browser scope: {scope}')
    return selectors[0]


def observe(scope, alpha_present):
    selector = ui.wait(lambda s: browser(s, scope, alpha_present), f'current {scope} rows')
    print(f'{scope}: Alpha {"present" if alpha_present else "absent"}; Beta row present; current inventory', flush=True)
    return selector


def change_scope(old, new):
    ui.adb.tap(ui.wait(lambda s: scope_selector(s, old), f'{old} selector').attrib)
    ui.adb.tap(ui.wait(lambda s: s.button(new), f'select {new}').attrib)


def before():
    ui.connect()
    ui.open_row('Beta')
    draft = f'Beta untouched {secrets.token_hex(5)} end'
    ui.adb.tap(ui.draft('Beta', '').attrib)
    ui.adb.input_text(draft)
    ui.adb.shell('input keyevent KEYCODE_BACK')
    ui.draft('Beta', draft)
    DRAFT.write_text(draft)
    pid = ui.pid()
    ui.require(pid.isdecimal(), 'missing Android process')
    Path('old-pid').write_text(pid)
    ui.back('Beta')
    tap(ui.BROWSER, ui.inbox)
    # Leaving the Inbox chat can retain its selection and clip browser rows.
    # A scope change clears the selection before the before/after observations.
    change_scope(FLAT, SPACE)
    observe(SPACE, True)
    change_scope(SPACE, FLAT)
    observe(FLAT, True)
    change_scope(FLAT, SPACE)
    observe(SPACE, True)


def after():
    ui.same_android_process()
    observe(SPACE, False)
    change_scope(SPACE, FLAT)
    observe(FLAT, False)
    tap('Inbox', lambda s: browser(s, FLAT, False))

    def inbox(screen):
        ui.saved(screen, 'Connected')
        screen.one('Inbox')
        ui.require(ui.ADDRESSES['Alpha'] not in ui.labels(screen), 'Alpha still in Inbox')

    tap(ui.ADDRESSES['Beta'], inbox)
    ui.draft('Beta', DRAFT.read_text())
    ui.same_android_process()


if __name__ == '__main__':
    ui.init()
    {'before': before, 'after': after}[sys.argv[1]]()
