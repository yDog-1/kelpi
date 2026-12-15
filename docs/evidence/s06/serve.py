#!/usr/bin/env python3
"""Provision a disposable Core and SSH endpoint without driving Android."""

import json
from pathlib import Path
import signal
import sys
from tempfile import TemporaryDirectory

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "s05"))
from host import LiveFixture


def stop(_signal, _frame):
    raise KeyboardInterrupt


def main():
    signal.signal(signal.SIGTERM, stop)
    try:
        with TemporaryDirectory(prefix="kelpi-s06-host-") as work:
            root = Path(work)
            fixture = LiveFixture(root)
            with fixture.start("complete"), fixture.observer():
                fixture.model.release.set()
                print(json.dumps({
                    "port": fixture.port,
                    "user": fixture.user,
                    "clientKey": str(root / "client"),
                    "hostKey": fixture.host_key,
                    "wrongKey": fixture.wrong_key,
                    "structuredTerminal": fixture.terminal,
                    "fallbackTerminal": fixture.fallback,
                    "commandLog": str(root / "ssh-commands"),
                }), flush=True)
                signal.pause()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
