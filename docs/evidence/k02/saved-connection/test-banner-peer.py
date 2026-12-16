#!/usr/bin/env python3
"""Exercise the pre-banner peer without ADB or Android."""
from concurrent.futures import Future, ThreadPoolExecutor
import socket
import threading
import unittest

from run import PRE_BANNER, drip_banner


class BannerPeerTest(unittest.TestCase):
    def run_peer(self, outcome, *, quiet_after_ready=False):
        fixture, client = socket.socketpair()
        with fixture, client, ThreadPoolExecutor() as worker:
            ready = Future()
            cancelling = threading.Event()
            result = worker.submit(drip_banner, fixture, ready, cancelling, limit=0.5, interval=0.02,
                                   quiet_after_ready=quiet_after_ready)
            client.settimeout(1)
            with client.makefile("rb") as lines:
                self.assertEqual(lines.readline(), PRE_BANNER)
                self.assertEqual(lines.readline(), PRE_BANNER)
            ready.result(timeout=1)
            if outcome != "early":
                cancelling.set()
            if outcome != "stays open":
                client.shutdown(socket.SHUT_RDWR)
            if outcome == "early":
                with self.assertRaisesRegex(RuntimeError, "before cancellation"):
                    result.result(timeout=1)
            elif outcome == "stays open":
                with self.assertRaisesRegex(RuntimeError, "did not observe Android close"):
                    result.result(timeout=1)
            else:
                result.result(timeout=1)
                self.assertNotEqual(fixture.fileno(), -1)

    def test_sees_close_after_cancel_without_closing_first(self):
        self.run_peer("cancelled")

    def test_sees_close_after_ready_when_peer_goes_silent(self):
        self.run_peer("deadline", quiet_after_ready=True)

    def test_rejects_close_before_cancel(self):
        self.run_peer("early")

    def test_rejects_an_open_socket_after_cancel(self):
        self.run_peer("stays open")


if __name__ == "__main__":
    unittest.main()
