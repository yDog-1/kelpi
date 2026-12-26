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

    def test_tap_evidence_requires_exact_request_and_live_original_pi(self):
        entry = {'terminal': 't1', 'pid': 42, 'startTicks': '100', 'space': 's1'}
        self.assertEqual(fixture.tap_request_method({'method': 'terminal.get', 'params': {'terminal': 't1'}}, entry), 'terminal.get')
        self.assertIsNone(fixture.tap_request_method({'method': 'terminal.get', 'params': {'terminal': 't2'}}, entry))
        self.assertIsNone(fixture.tap_request_method({'method': 'doc.get', 'params': {'name': 'other'}}, entry))
        self.assertEqual(fixture.tap_request_method({'method': 'doc.get', 'params': {'name': 'herdr-app'}}, entry), 'doc.get')
        result = {'result': {'address': 't1', 'state': 'live', 'pid': 42}}
        self.assertTrue(fixture.tap_result_valid('terminal.get', result, entry))
        result['result']['pid'] = 43
        self.assertFalse(fixture.tap_result_valid('terminal.get', result, entry))
        with patch.object(fixture, 'ticks', return_value='101'):
            result['result']['pid'] = 42
            self.assertFalse(fixture.tap_result_valid('terminal.get', result, entry))
        doc = {'result': {'version': 7, 'value': {'spaces': [{'id': 's1', 'tabs': [{'root': {'type': 'block', 'content': {'terminal': 't2'}}}]}]}}}
        self.assertTrue(fixture.tap_result_valid('doc.get', doc, entry))
        doc['result']['version'] = True
        self.assertFalse(fixture.tap_result_valid('doc.get', doc, entry))
        doc['result']['version'] = 7
        doc['result']['value']['spaces'][0]['tabs'][0]['root']['content']['terminal'] = 't1'
        self.assertFalse(fixture.tap_result_valid('doc.get', doc, entry))
        self.assertFalse(fixture.tap_result_valid('doc.get', {'error': {}}, entry))

    def test_membership_uses_nested_panes_and_rejects_invalid_group(self):
        block = lambda address: {'type': 'block', 'content': {'terminal': address}}
        document = {'value': {'spaces': [{'id': 's1', 'tabs': [{'root': {
            'type': 'row', 'children': [block('t2'), {'type': 'column',
                'children': [block('t3')]}]}}]}]}}
        self.assertEqual(fixture.members('s1', document), ['t2', 't3'])
        document['value']['spaces'][0]['tabs'][0]['root']['children'] = []
        with self.assertRaises(RuntimeError):
            fixture.members('s1', document)


class SubscriptionGateTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.sent = []
        self.log = io.StringIO()
        self.parked = False
        self.gate = fixture.SubscriptionGate(self.root, self.sent.append,
                                             lambda *record: record, self.log,
                                             lambda: (1, 2) if self.parked else None)

    def test_split_combined_event_and_ordered_release(self):
        self.gate.subscribed({'result': {'channel': 7}})
        (self.root / 'arm').touch()
        self.parked = True
        event = b'{"method":"event","params":{"type":"doc","data":{"name":"herdr-app","version":2},"seq":9}}\n'
        before = b'{"method":"heartbeat"}\n'
        after = b'{"method":"heartbeat","params":{"seq":10}}\n'
        self.gate.record((7, 0, before + event[:25]))
        self.assertEqual(self.sent, [(7, 0, before)])
        self.gate.record((7, 0, event[25:] + after[:8]))
        self.assertTrue((self.root / 'held').exists())
        self.gate.record((7, 0, after[8:]))
        self.gate.record((8, 2, b''))
        self.gate.record((0, 0, b'rpc reply'))
        self.assertEqual(self.sent[-1], (0, 0, b'rpc reply'))
        self.assertTrue(self.gate.release())
        stream = b''.join(body for ch, kind, body in self.sent if ch == 7 and kind == 0)
        self.assertEqual(stream, before + event + after)
        self.assertIn((8, 2, b''), self.sent)
        self.assertTrue((self.root / 'released').exists())
        self.assertIn('"seq":9', self.log.getvalue())

    def test_requires_successful_subscription_matching_doc_and_parked_state(self):
        event = b'{"method":"event","params":{"type":"doc","data":{"name":"herdr-app","version":2}}}\n'
        self.gate.subscribed({'error': {'code': -1}})
        (self.root / 'arm').touch()
        self.gate.record((7, 0, event))
        self.assertEqual(self.sent, [(7, 0, event)])
        self.gate.subscribed({'result': {'channel': 7}})
        self.gate.record((7, 0, event))
        self.parked = True
        self.gate.record((7, 0, event.replace(b'herdr-app', b'other-doc')))
        self.gate.record((7, 0, event.replace(b'"type":"doc"', b'"machine":"remote","type":"doc"')))
        self.assertFalse((self.root / 'held').exists())
        self.gate.record((7, 0, event))
        self.assertTrue((self.root / 'held').exists())
        self.assertFalse((self.root / 'arm').exists())

    def test_queued_older_event_is_not_held_after_park(self):
        self.gate.subscribed({'result': {'channel': 7}})
        (self.root / 'arm').touch()
        self.parked = True
        old = b'{"method":"event","params":{"type":"doc","data":{"name":"herdr-app","version":1}}}\n'
        self.gate.record((7, 0, old))
        self.assertFalse((self.root / 'held').exists())
        for version in (b'3', b'true', b'"2"', b'null'):
            self.gate.record((7, 0, old.replace(b'"version":1', b'"version":' + version)))
            self.assertFalse((self.root / 'held').exists())
        current = old.replace(b'"version":1', b'"version":2')
        self.gate.record((7, 0, current))
        self.assertTrue((self.root / 'held').exists())
        self.assertTrue(self.gate.release())
        self.assertEqual(b''.join(body for _, _, body in self.sent),
                         old + b''.join(old.replace(b'"version":1', b'"version":' + v)
                                        for v in (b'3', b'true', b'"2"', b'null')) + current)

    def test_equal_pre_and_post_versions_do_not_hold(self):
        self.gate.is_parked = lambda: (2, 2)
        self.gate.subscribed({'result': {'channel': 7}})
        (self.root / 'arm').touch()
        self.gate.record((7, 0, b'{"method":"event","params":{"type":"doc","data":{"name":"herdr-app","version":2}}}\n'))
        self.assertFalse((self.root / 'held').exists())

    def test_missed_while_armed_or_held_fails_closed(self):
        self.gate.subscribed({'result': {'channel': 7}})
        (self.root / 'arm').touch()
        self.parked = True
        event = b'{"method":"event","params":{"type":"doc","data":{"name":"herdr-app","version":2}}}\n'
        self.gate.record((7, 0, event))
        self.gate.record((7, 0, b'{"method":"miss'))
        self.gate.record((7, 0, b'ed","params":{}}\n'))
        self.assertTrue((self.root / 'invalid').exists())
        self.assertFalse(self.gate.release())
        self.assertEqual(self.sent, [])
        self.assertFalse((self.root / 'released').exists())

    def test_partial_line_after_release_is_completed_once(self):
        self.gate.subscribed({'result': {'channel': 7}})
        (self.root / 'arm').touch()
        self.parked = True
        event = b'{"method":"event","params":{"type":"doc","data":{"name":"herdr-app","version":2}}}\n'
        self.gate.record((7, 0, event + b'{"method":'))
        self.assertTrue(self.gate.release())
        self.gate.record((7, 0, b'"heartbeat"}\n'))
        self.assertEqual(b''.join(body for _, _, body in self.sent), event + b'{"method":"heartbeat"}\n')

    def test_missed_before_target_prevents_hold(self):
        self.gate.subscribed({'result': {'channel': 7}})
        (self.root / 'arm').touch()
        self.parked = True
        self.gate.record((7, 0, b'{"method":"missed"}\n'))
        self.gate.record((7, 0, b'{"method":"event","params":{"type":"doc","data":{"name":"herdr-app","version":2}}}\n'))
        self.assertTrue((self.root / 'invalid').exists())
        self.assertFalse((self.root / 'held').exists())


if __name__ == '__main__':
    unittest.main()
