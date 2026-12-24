import unittest
from unittest.mock import patch

from probe import Collector, Sink, n01, serve


class CollectorTest(unittest.TestCase):
    def test_foreground_event_does_not_interrupt_completion(self):
        events = [
            {"seq": 1, "type": "status", "data": {"status": {"app": "pi", "state": "working"}}},
            {"seq": 2, "type": "foreground", "data": None},
            {"seq": 3, "type": "status", "data": {"status": {
                "app": "pi", "state": "done", "msg": "Synthetic private content",
            }}},
        ]
        messages = [{"method": "event", "params": event} for event in events]
        with serve(Sink) as sink, patch.object(n01, "rpc", return_value={"seq": 0}), \
                patch.object(n01, "receive", side_effect=messages):
            sink.received = []
            collector = Collector(object(), "fixture-terminal", sink.server_port, "fixture-id")
            collector.until("status", "working")
            self.assertEqual(sink.received, [])
            self.assertEqual(collector.until("status", "done"), events[-1])
            self.assertEqual(sink.received, [b'{"id": "fixture-id", "kind": "completion"}'])


if __name__ == "__main__":
    unittest.main()
