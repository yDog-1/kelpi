"""Record existing UI samples and input in the private status replay lease."""
import json
from pathlib import Path
import time

import drive

LOG = Path('diagnostics/ui.jsonl')
PHASES = {
    'Chat', 'Inbox', 'Back to Inbox', 'Back to spaces and terminals',
    'Ready to send', 'Sending…', 'Sent. Waiting for response…', 'Receiving…',
    'Response finished', 'Response interrupted.', 'Send failed.', 'Send',
    'This agent is no longer available.', 'Cannot verify a Pi process for this terminal.',
    'Connected', 'Connecting…',
    'Disconnected', 'Draft saved', 'Saving draft…',
    'Working', 'Unknown', 'Unknown · Stale snapshot',
}
stage = None


def write(event, **fields):
    if LOG.parent.is_dir():
        with LOG.open('a') as log:
            print(json.dumps(dict(epoch_ns=time.time_ns(), stage=stage, event=event, **fields)), file=log)


def tap(label, attrs):
    write('tap', label=label, bounds=attrs['bounds'])


def sample(screen, began):
    labels = PHASES | set(drive.ADDRESSES.values())
    controls = [(n.get('text'), n.get('bounds')) for n in screen.nodes if n.get('text') in labels]
    edit = [dict(bounds=n.get('bounds'), enabled=n.get('enabled'),
                 has_text=n.get('text') not in (None, '', 'Message'))
            for n in screen.nodes if n.get('class') == 'android.widget.EditText']
    write('hierarchy', capture_started_ns=began, controls=controls, edit=edit)


def attach(action):
    global stage
    stage = action
    if LOG.parent.is_dir():
        drive.on_screen = sample
        drive.on_tap = tap
        write('start')
