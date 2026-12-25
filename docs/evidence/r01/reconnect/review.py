"""Operate the ordinary launcher through the private W01 ADB transport."""

import sys
import time

IDLE = 'Ready to send'
FINISHED = 'Response finished'
PHASES = (
    IDLE, FINISHED, 'Sending…', 'Sent. Waiting for response…', 'Receiving…',
    'Response interrupted.', 'Send failed.', 'Session changed. Your message was not sent.',
    'Send outcome unknown. It may have been received; it will not be resent automatically.',
)


def outcome(visible, selected, reply):
    if not {'Connected', selected} <= visible:
        return 1
    phases = visible.intersection(PHASES)
    if phases == {FINISHED} and reply in visible:
        return 0
    if phases == {IDLE} and reply not in visible:
        return 42
    return 1


def inspect(state, prompt):
    from ui import find, nodes

    selected = state['address'] + ' (selected)'
    reply = 'W01 reply ' + prompt
    labels = ('Connected', selected, *PHASES, reply)
    last = None
    visible = set()
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        snapshot = [n for n in nodes() if n.get('package') == 'jp.ydog.kelpi']
        shown = [label for label in labels if find(snapshot, 'text', label)]
        if shown != last:
            print('Foreground UI:', shown, flush=True)
            last = shown
        visible = set(shown)
        if outcome(visible, selected, reply) == 0:
            return 0
    result = outcome(visible, selected, reply)
    if result != 42:
        print('Reconnect UI did not show a finished reply or the known idle state', file=sys.stderr)
    return result


def main():
    from ui import center, draft, find, load, nodes, shell

    command, prompt = sys.argv[1:]
    state = load()
    if command == 'send':
        x, y = center(draft(state, prompt))
        shell(f'input tap {x} {y}')
        print('Send:', prompt)
    elif command == 'diagnose':
        labels = ('Connected', state['address'] + ' (selected)', *PHASES, prompt, 'Send')
        snapshot = nodes()
        print('UI after Send:', [label for label in labels if find(snapshot, 'text', label)])
    elif command == 'inspect':
        return inspect(state, prompt)
    else:
        raise ValueError(command)
    return 0


if __name__ == '__main__':
    sys.exit(main())
