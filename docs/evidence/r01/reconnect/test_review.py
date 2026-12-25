import unittest

from review import outcome


class ReconnectOutcomeTest(unittest.TestCase):
    selected = 't2 (selected)'
    reply = 'W01 reply w01control123'

    def result(self, *labels):
        return outcome({'Connected', self.selected, *labels}, self.selected, self.reply)

    def test_exact_finished_reply_passes(self):
        self.assertEqual(self.result('Response finished', self.reply), 0)

    def test_idle_without_reply_reproduces_the_regression(self):
        self.assertEqual(self.result('Ready to send'), 42)

    def test_exact_reply_without_finished_status_is_unverified(self):
        self.assertEqual(self.result(self.reply), 1)
        self.assertEqual(self.result('Ready to send', self.reply), 1)

    def test_processing_without_reply_is_unverified(self):
        for phase in ('Sending…', 'Sent. Waiting for response…', 'Receiving…'):
            with self.subTest(phase=phase):
                self.assertEqual(self.result(phase), 1)
                self.assertEqual(self.result(phase, 'Ready to send'), 1)

    def test_wrong_terminal_is_unverified(self):
        self.assertEqual(outcome({'Connected', 't1 (selected)', 'Ready to send'}, self.selected, self.reply), 1)
