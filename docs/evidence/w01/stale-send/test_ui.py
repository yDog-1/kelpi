"""Offline checks for the stale-send input boundary."""

import importlib.util
import os
from pathlib import Path
import unittest
from unittest.mock import patch

with patch.dict(os.environ, {'ADB': '/unused/adb'}):
    spec = importlib.util.spec_from_file_location('stale_send_ui', Path(__file__).with_name('ui.py'))
    ui = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(ui)


class TapBoundaryTest(unittest.TestCase):
    def test_validation_precedes_arm_and_arm_immediately_precedes_input(self):
        events = []
        state = {'status': 'staged', 'space': 'W01-test', 'address': 't1', 'text': 'draft'}
        node = {'bounds': '[0,0][20,20]'}

        def record(name, result=None):
            def call(*args, **kwargs):
                events.append(name)
                return result
            return call

        with patch.object(ui.sys, 'argv', ['ui.py', 'tap', '--arm-ssh', '-p', '22222']), \
             patch.object(ui, 'load', return_value=state), \
             patch.object(ui, 'nodes', side_effect=record('hierarchy', [])), \
             patch.object(ui, 'assert_context', side_effect=record('context')), \
             patch.object(ui, 'enabled_send', side_effect=record('send', node)), \
             patch.object(ui, 'find', side_effect=record('draft', node)), \
             patch.object(ui, 'save', side_effect=record('save')), \
             patch.object(ui.subprocess, 'run', side_effect=record('arm')), \
             patch.object(ui, 'shell', side_effect=record('input')), \
             patch.object(ui.time, 'sleep'):
            ui.main()
        self.assertEqual(events, ['hierarchy', 'context', 'send', 'draft', 'save', 'arm', 'input'])
        self.assertEqual(state['status'], 'tapped')

    def test_failed_validation_does_not_arm_or_tap(self):
        state = {'status': 'staged', 'space': 'W01-test', 'address': 't1', 'text': 'draft'}
        with patch.object(ui.sys, 'argv', ['ui.py', 'tap', '--arm-ssh', '-p', '22222']), \
             patch.object(ui, 'load', return_value=state), \
             patch.object(ui, 'nodes', return_value=[]), \
             patch.object(ui, 'assert_context', side_effect=RuntimeError('wrong scope')), \
             patch.object(ui.subprocess, 'run') as arm, patch.object(ui, 'shell') as shell:
            with self.assertRaisesRegex(RuntimeError, 'wrong scope'):
                ui.main()
        arm.assert_not_called()
        shell.assert_not_called()
        self.assertEqual(state['status'], 'staged')


class RejectWaitTest(unittest.TestCase):
    def test_waits_past_early_sending_samples_for_exact_rejection(self):
        state = {'status': 'tapped', 'space': 'W01-test', 'address': 't1', 'text': 'draft'}
        context = [{'content-desc': 'Space: W01-test'}, {'text': 't1 (selected)'}, {'text': 'draft'}]
        sending = context + [{'text': 'Sending…'}]
        rejected = context + [{'text': 'Send failed.'}, {'text': ui.REASON}]
        for snapshot in sending + rejected:
            snapshot['bounds'] = '[0,0][20,20]'
        with patch.object(ui.sys, 'argv', ['ui.py', 'reject']), \
             patch.object(ui, 'load', return_value=state), \
             patch.object(ui, 'nodes', side_effect=[sending] * 5 + [rejected]), \
             patch.object(ui, 'save') as save, \
             patch.object(ui.time, 'monotonic', side_effect=iter(range(30))), \
             patch.object(ui.time, 'sleep'):
            ui.main()
        save.assert_called_once_with(state)
        self.assertEqual(state['status'], 'rejected')


if __name__ == '__main__':
    unittest.main()
