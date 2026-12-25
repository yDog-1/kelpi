"""Operate the ordinary launcher through the private W01 ADB transport."""

import sys
import time

from ui import center, draft, find, load, nodes, shell


def inspect(state, prompt):
    selected = state['address'] + ' (selected)'
    reply = 'W01 reply ' + prompt
    labels = ('Connected', selected, 'Ready to send', 'Response finished', reply)
    last = None
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        snapshot = [n for n in nodes() if n.get('package') == 'jp.ydog.kelpi']
        visible = [label for label in labels if find(snapshot, 'text', label)]
        if visible != last:
            print('Foreground UI:', visible, flush=True)
            last = visible
        if 'Connected' in visible and selected in visible:
            if 'Response finished' in visible and reply in visible:
                return
    if 'Connected' not in last or selected not in last:
        raise RuntimeError('Same connected terminal not established')
    sys.exit(42)


command, prompt = sys.argv[1:]
state = load()
if command == 'send':
    x, y = center(draft(state, prompt))
    shell(f'input tap {x} {y}')
    print('Send:', prompt)
elif command == 'diagnose':
    labels = ('Connected', state['address'] + ' (selected)', 'Ready to send', 'Sending…',
              'Send failed.', 'Session changed. Your message was not sent.', prompt, 'Send')
    snapshot = nodes()
    print('UI after Send:', [label for label in labels if find(snapshot, 'text', label)])
elif command == 'inspect':
    inspect(state, prompt)
else:
    raise ValueError(command)
