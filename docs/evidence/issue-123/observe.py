#!/usr/bin/env python3
"""Read the disposable guest's Core/Pi identity and synthetic turn journal."""
import json
from pathlib import Path
import subprocess
import sys

address, prompt, reply = sys.argv[1:]
terminal = json.loads(subprocess.check_output(['hc', 'get', address, '--json'], text=True, timeout=10))
if terminal['address'] != address or terminal['state'] != 'live':
    raise RuntimeError('Pi terminal is not live')
pid = terminal['pid']
ticks = Path(f'/proc/{pid}/stat').read_text().rsplit(') ', 1)[1].split()[19]
records = [json.loads(line) for line in Path('/home/w01/session.jsonl').read_text().splitlines()]
session = records[0]['id']

def text(message):
    value = message.get('content', '')
    if isinstance(value, str):
        return value
    if isinstance(value, list):
        return ''.join(part.get('text', '') for part in value if isinstance(part, dict) and part.get('type') == 'text')
    return ''

messages = [record['message'] for record in records if record.get('type') == 'message']
print(json.dumps({'address': address, 'pid': pid, 'start_ticks': ticks, 'session': session,
                  'prompts': sum(r.get('type') == 'custom_message' and r.get('customType') == 'kelpi-s02-prompt'
                                 and r.get('content') == prompt for r in records),
                  'replies': sum(m.get('role') == 'assistant' and reply in text(m)
                                 and not m.get('errorMessage') for m in messages),
                  'receipts': int(Path('/home/w01/receipts').read_text())}))
