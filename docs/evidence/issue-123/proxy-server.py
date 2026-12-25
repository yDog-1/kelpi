#!/usr/bin/env python3
"""Run the existing disposable TCP cut proxy until terminated."""
import signal
import threading
from pathlib import Path
from proxy import Proxy, controller

class ReconnectProxy(Proxy):
    def command(self, command):
        if command == 'connected':
            with self.lock:
                return f'connected:{len(self.connections)}'
        return super().command(command)


proxy = ReconnectProxy(22222, "normal")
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
