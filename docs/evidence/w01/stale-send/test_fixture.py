"""Offline checks for the stale-send fixture's membership and delivery evidence."""

import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import fixture


class FixtureEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        root = Path(self.tmp.name)
        self.requests = root / 'requests.jsonl'
        self.transcript = root / 'session.jsonl'
        state = root / 'state.json'
        state.write_text(json.dumps([{'terminal': 't1', 'pid': 42, 'startTicks': '100',
                                      'sessionFile': str(self.transcript)}]))
        self.requests.write_text('')
        self.transcript.write_text('')
        for name, value in [('ROOT', root), ('STATE', state)]:
            patcher = patch.object(fixture, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)
        for name, value in [('terminal', {'state': 'live', 'pid': 42}), ('ticks', '100')]:
            patcher = patch.object(fixture, name, return_value=value)
            patcher.start()
            self.addCleanup(patcher.stop)

    def write_records(self, prompts, transcript_prompts):
        self.requests.write_text(''.join(json.dumps({'user_messages': [p]}) + '\n' for p in prompts))
        self.transcript.write_text(''.join(json.dumps({'type': 'custom_message',
            'customType': 'kelpi-s02-prompt', 'content': p}) + '\n' for p in transcript_prompts))

    def verify(self, prompt, expected):
        with contextlib.redirect_stdout(io.StringIO()):
            fixture.verify(prompt, expected)

    def test_stale_draft_has_no_delivery_after_control(self):
        self.write_records(['control'], ['control'])
        self.verify('w01stale123', 0)

    def test_detects_stale_delivery_and_duplicate_requests(self):
        self.write_records(['control', 'w01stale123'], ['control', 'w01stale123'])
        with self.assertRaises(SystemExit):
            self.verify('w01stale123', 0)
        self.verify('w01stale123', 1)
        self.write_records(['control', 'w01stale123', 'w01stale123'],
                           ['control', 'w01stale123', 'w01stale123'])
        with self.assertRaises(SystemExit):
            self.verify('w01stale123', 1)

    def test_detects_transcript_only_delivery_and_changed_pi(self):
        self.write_records(['control'], ['control', 'w01stale123'])
        with self.assertRaises(SystemExit):
            self.verify('w01stale123', 0)
        self.write_records(['control'], ['control'])
        with patch.object(fixture, 'ticks', return_value='101'):
            with self.assertRaises(RuntimeError):
                self.verify('w01stale123', 0)

    def test_membership_uses_nested_panes_and_rejects_invalid_group(self):
        block = lambda address: {'type': 'block', 'content': {'terminal': address}}
        document = {'value': {'spaces': [{'id': 's1', 'tabs': [{'root': {
            'type': 'row', 'children': [block('t2'), {'type': 'column',
                'children': [block('t3')]}]}}]}]}}
        self.assertEqual(fixture.members('s1', document), ['t2', 't3'])
        document['value']['spaces'][0]['tabs'][0]['root']['children'] = []
        with self.assertRaises(RuntimeError):
            fixture.members('s1', document)


if __name__ == '__main__':
    unittest.main()
