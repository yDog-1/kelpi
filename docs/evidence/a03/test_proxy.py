#!/usr/bin/env python3
"""Check the loopback proxy's cut and cleanup behavior."""
import socket
import unittest

from proxy import Proxy, controller


class ProxyTest(unittest.TestCase):
    def test_cut_rejects_and_cleanup_closes_idle_connections(self):
        target = socket.socket()
        target.bind(("127.0.0.1", 0))
        target.listen()
        target.settimeout(3)
        proxy = Proxy(target.getsockname()[1], "normal")
        control = controller(proxy)
        client = socket.create_connection(("127.0.0.1", proxy.port), timeout=3)
        upstream, _ = target.accept()
        idle_control = socket.create_connection(control.server_address, timeout=3)
        try:
            self.assertEqual(proxy.command("cut"), "cut:1")
            self.assertEqual(client.recv(1), b"")
            rejected = socket.create_connection(("127.0.0.1", proxy.port), timeout=3)
            with rejected:
                try:
                    self.assertEqual(rejected.recv(1), b"")
                except ConnectionResetError:
                    pass
            with proxy.lock:
                self.assertIn("rejected", proxy.events)
            self.assertEqual(proxy.command("restore"), "ok")
            active = socket.create_connection(("127.0.0.1", proxy.port), timeout=3)
            active_upstream, _ = target.accept()
            try:
                proxy.close()
                self.assertEqual(active.recv(1), b"")
            finally:
                active.close()
                active_upstream.close()
        finally:
            control.shutdown()
            control.server_close()
            proxy.close()
            idle_control.close()
            client.close()
            upstream.close()
            target.close()


if __name__ == "__main__":
    unittest.main()
