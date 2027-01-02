#!/usr/bin/env python3
"""Ordinary APK replay; launch only through the isolated W01 guest harness."""

import base64
from collections import Counter
import json
from pathlib import Path
import re
import subprocess
import sys

PNG = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC'


def instrument(source):
    source = Path(source).read_text()
    # Only change the disposable guest's replies. The installed image operation still admits the real input.
    patches = {
        '  function send(socket: Socket, value: object, end = false) {': '''
    const target = process.env.KELPI_IMAGE_REPLAY;
    const record = value as Record<string, any>;
    if (record.kind === "identity" && (target === "Plain" || target === "Wrong")) {
      if (target === "Wrong" && record.capabilities?.[imageOp] === imageOp) {
        record.capabilities = { ...record.capabilities, [imageOp]: "wrong-schema" };
      }
      appendFileSync(process.env.KELPI_IMAGE_AUDIT!, `identity ${target} ${record.capabilities?.[imageOp] ?? "absent"}\\n`);
    }
    if (target === "Slow" && record.kind === "image-prepared") {
      appendFileSync(process.env.KELPI_IMAGE_AUDIT!, "prepared Slow\\n");
      setTimeout(() => { if (!socket.destroyed) socket.write(JSON.stringify(value) + "\\n"); }, 12000);
      return;
    }
    if (target === "Lost" && record.requestId) {
      if (end) socket.end();
      return;
    }''',
        '        if (prepared) {': '''
          if (request.op === imageOp) appendFileSync(process.env.KELPI_IMAGE_AUDIT!, `payload ${process.env.KELPI_IMAGE_REPLAY}\\n`);''',
    }
    for marker, addition in patches.items():
        assert source.count(marker) == 1, marker
        source = source.replace(marker, marker + addition)
    print('import { appendFileSync } from "node:fs";', source, sep='\n')


def replay(ssh_options):
    import ui

    ui.save_and_connect()
    ui.shell('wm density 220')
    ui.lookup('text', 'Connected')
    targets = {entry['name']: entry for entry in json.loads(Path('fixture.json').read_text())}
    assert set(targets) == {'Alpha', 'Beta', 'Plain', 'Wrong', 'Lost', 'Slow', 'Raw'}

    def guest(command, timeout=20):
        return subprocess.check_output(['ssh', *ssh_options, 'w01@127.0.0.1', command], text=True, timeout=timeout)

    def tap(label):
        ui.tap(ui.lookup('text', label, enabled=True))

    def visible(label):
        ui.lookup('text', label)

    def absent(label):
        assert not ui.find(ui.nodes(), 'text', label), label

    def open_target(name):
        address = targets[name]['terminal']
        print('Opening test destination:', name, address, flush=True)
        try:
            ui.select_scope('Unplaced' if name == 'Raw' else 'W01-' + name)
            if name in ('Alpha', 'Beta'):
                tap('Show pane map')
                _, y = ui.center(ui.lookup('text', 'Hide pane map'))
                for _ in range(5):
                    rows = [n for n in ui.nodes() if n.get('text', '').startswith(f'W01-{name} / ')
                            and n['text'].endswith(' / ' + address)]
                    if rows:
                        row, = rows
                        ui.tap(row)
                        break
                    ui.shell(f'input swipe 500 {y+180} 500 {y+30} 300')
                else:
                    raise RuntimeError(f'Exact pane row not visible for {name}')
            else:
                ui.select_terminal(address)
                for _ in range(5):
                    nodes = ui.nodes()
                    if ui.find(nodes, 'text', 'Back to chat'):
                        break
                    if node := ui.find(nodes, 'text', 'Open terminal', True):
                        ui.tap(node)
                    else:
                        _, y = ui.center(ui.lookup('text', address + ' (selected)'))
                        ui.shell(f'input swipe 500 {y} 500 {y-180} 300')
            visible('Back to chat')
            tap('Paste text')
        except Exception:
            # The fixture has no user media, keys, or host addresses in this UI snapshot.
            labels = [n['text'] for n in ui.nodes() if n.get('text') in ('Back to chat', 'Paste text', 'Open terminal')
                      or n.get('text', '').startswith(('Terminal connection failed', 'Pane unavailable', 'Terminal detached'))]
            print('Terminal UI markers:', labels, flush=True)
            raise

    def close_target():
        tap('Cancel')
        tap('Back to chat')

    media = 'content://media/external_primary/images/media'
    title = 'KelpiSynthetic248.png'
    ui.shell(f'content insert --uri {media} --bind _display_name:s:{title} --bind mime_type:s:image/png '
             '--bind relative_path:s:Pictures/ --bind is_pending:i:1')
    query = ui.shell(f'content query --uri "{media}?includePending=1" --projection _id:_display_name')
    uri = f'{media}/{re.fullmatch(r"Row: 0 _id=(\d+), _display_name=" + re.escape(title), query)[1]}'
    subprocess.run([*ui.ADB, 'shell', '-T', 'content', 'write', '--uri', uri],
                   input=base64.b64decode(PNG), check=True, timeout=10)
    ui.shell(f'content update --uri {uri} --bind is_pending:i:0')

    def picker():
        tap('Choose image')
        for _ in range(10):
            thumbnails = [n for n in ui.nodes() if n.get('resource-id', '').endswith(':id/icon_thumbnail')]
            if thumbnails:
                thumbnail, = thumbnails
                return thumbnail
        raise RuntimeError('Synthetic image not visible in Android picker')

    def attach():
        ui.tap(picker())
        visible('Selected PNG')

    def counts(expected):
        payloads = Counter(line.removeprefix('payload ') for line in guest('cat ~/.w01-stale-send/images.log').splitlines()
                           if line.startswith('payload '))
        requests = [json.loads(line) for line in guest('stale-send requests').splitlines()]
        assert dict(payloads) == expected, payloads
        assert Counter(r['model'] for r in requests) == Counter({k.lower(): v for k, v in expected.items()}), requests
        for request in requests:
            content, = request['user_messages']
            image, = [part['image_url']['url'] for part in content if part['type'] == 'image_url']
            assert image == 'data:image/png;base64,' + PNG
            if request['model'] == 'beta':
                assert [part['text'] for part in content if part['type'] == 'text'] == ['SyntheticCaption248']
        print('Image payloads / model requests:', dict(payloads), dict(Counter(r['model'] for r in requests)), flush=True)

    open_target('Alpha')
    picker()
    ui.shell('input keyevent KEYCODE_BACK')
    attach()
    tap('Remove image')
    tap('Cancel')
    tap('Paste text')
    counts({})
    stale = picker()
    guest('stale-send image-park')
    ui.tap(stale)
    visible('Image target changed. Reopen the composer to select an image.')
    absent('Send image')
    close_target()

    for name, offered in (('Plain', 'absent'), ('Wrong', 'wrong-schema')):
        open_target(name)
        visible('Image input is unavailable for this Pi.')
        absent('Choose image')
        assert f'identity {name} {offered}' in guest('cat ~/.w01-stale-send/images.log').splitlines()
        close_target()
    counts({})

    open_target('Beta')
    attach()
    ui.fill('Caption (optional)', 'SyntheticCaption248')
    tap('Send image')
    visible('Image sent. Reopen the composer to select another image.')
    close_target()
    counts({'Beta': 1})

    open_target('Lost')
    attach()
    tap('Send image')
    visible('Image delivery could not be confirmed. Check the original Pi; this image cannot be resent here.')
    # UIAutomator can report enabled on Compose nodes that cannot take an action.
    # Tap the rendered control anyway; it must leave the warning and delivery counts unchanged.
    ui.tap(ui.lookup('text', 'Send image'))
    visible('Image delivery could not be confirmed. Check the original Pi; this image cannot be resent here.')
    counts({'Beta': 1, 'Lost': 1})
    close_target()
    counts({'Beta': 1, 'Lost': 1})

    open_target('Raw')
    ui.fill('Text', 'OrdinaryPaste248')
    tap('Cancel')
    assert not guest('od -An -tx1 ~/.w01-stale-send/raw/input.bin').strip()
    tap('Paste text')
    ui.fill('Text', 'OrdinaryPaste248')
    tap('Paste')
    assert bytes.fromhex(guest('od -An -tx1 ~/.w01-stale-send/raw/input.bin')) == b'\x1b[200~OrdinaryPaste248\x1b[201~'
    tap('Back to chat')
    print('Raw PTY: 0 on Cancel; exactly one bracketed paste without Enter', flush=True)

    open_target('Slow')
    attach()
    tap('Send image')
    try:
        guest('stale-send image-cut-after-prepare', timeout=40)
    except subprocess.SubprocessError:
        statuses = {'Sending image…', 'Image was not sent.', 'Image target changed. This image was not sent.',
                    'Image sent. Reopen the composer to select another image.',
                    'Image delivery could not be confirmed. Check the original Pi; this image cannot be resent here.'}
        print('Slow composer status:', [n['text'] for n in ui.nodes() if n.get('text') in statuses], flush=True)
        raise
    visible('Image target changed. This image was not sent.')
    # The dialog survives reconnect, but the old terminal screen does not.
    tap('Cancel')
    visible('Connected')
    visible('Select a session')
    open_target('Lost')
    ui.lookup('text', 'Choose image', enabled=True)
    close_target()
    counts({'Beta': 1, 'Lost': 1})


if __name__ == '__main__':
    command, *args = sys.argv[1:]
    if command == 'instrument':
        instrument(*args)
    elif command == 'run':
        replay(args)
    else:
        raise SystemExit(2)
