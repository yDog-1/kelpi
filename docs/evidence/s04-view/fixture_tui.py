#!/usr/bin/env python3
import json
import os
from pathlib import Path
import select
import termios
import tty


def event(**fields):
    with Path("tui-events.jsonl").open("a") as log:
        print(json.dumps(fields), file=log)


def main():
    fd = 0
    original = termios.tcgetattr(fd)
    selected = False
    pending = b""
    dimensions = None
    tty.setraw(fd)
    print("\x1b[?1049h\x1b[?25l", end="", flush=True)
    event(start=os.getpid())
    try:
        dirty = True
        while True:
            size = os.get_terminal_size(fd)
            if size != dimensions:
                event(grid=list(size))
                dimensions = size
                dirty = True
            if dirty:
                color = "37;143;93" if selected else "49;90;165"
                print(
                    f"\x1b[2J\x1b[H\x1b[48;2;{color}m S04 CUSTOM TUI \x1b[0m\r\n"
                    f"Selection: {'SECOND' if selected else 'FIRST'}\r\n"
                    f"Grid: {size.columns}x{size.lines}\r\n"
                    "Down selects. X exits.", end="", flush=True,
                )
                dirty = False
            if Path("ask-terminal").exists():
                Path("ask-terminal").unlink()
                # Core 0.1.23 forwards this private status request to the viewer.
                print("\x1b[?5n", end="", flush=True)
                event(query=True)
            if Path("redraw-terminal").exists():
                Path("redraw-terminal").unlink()
                dirty = True
            if not select.select([fd], [], [], 0.05)[0]:
                continue
            data = os.read(fd, 4096)
            if not data:
                return
            event(input=data.hex())
            pending = (pending + data)[-128:]
            if b"\x1b[B" in pending or b"\x1bOB" in pending:
                selected = True
                dirty = True
                pending = b""
                event(selection="SECOND")
            if b"x" in data:
                return
    finally:
        termios.tcsetattr(fd, termios.TCSANOW, original)
        print("\x1b[?25h\x1b[?1049l", end="", flush=True)
        event(exit=True)


if __name__ == "__main__":
    main()
