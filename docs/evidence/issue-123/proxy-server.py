#!/usr/bin/env python3
"""Run the existing disposable TCP cut proxy until terminated."""
import signal
import threading
from pathlib import Path
from proxy import Proxy, controller

class ReconnectProxy(Proxy):
    def __init__(self, target_port):
        self.forwarded = 0
        super().__init__(target_port, 'normal')

    def relay(self, client, upstream):
        with self.lock:
            self.forwarded += 1
        super().relay(client, upstream)

    def command(self, command):
        if command in ('connected', 'forwarded'):
            with self.lock:
                count = len(self.connections) if command == 'connected' else self.forwarded
                return f'{command}:{count}'
        return super().command(command)


proxy = ReconnectProxy(22222)
control = controller(proxy)
Path("proxy-ports").write_text(f"{proxy.port} {control.server_address[1]}\n")
stop = threading.Event()
signal.signal(signal.SIGTERM, lambda *_: stop.set())
signal.signal(signal.SIGINT, lambda *_: stop.set())
try:
    stop.wait()
finally:
    control.shutdown()
    control.server_close()
    proxy.close()
