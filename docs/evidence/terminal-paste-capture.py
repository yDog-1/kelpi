#!/usr/bin/env python3
import argparse
import os
from pathlib import Path
import select
import sys
import termios
import tty


def main():
    parser = argparse.ArgumentParser(description="Record raw input from a disposable terminal.")
    parser.add_argument("directory", type=Path)
    directory = parser.parse_args().directory
    fd = sys.stdin.fileno()
    original = termios.tcgetattr(fd)
    mode_file = directory / "bracketed-paste"

    with (directory / "input.bin").open("xb", buffering=0) as capture:
        enabled = None
        try:
            tty.setraw(fd)
            while True:
                requested = mode_file.is_file()
                if requested != enabled:
                    enabled = requested
                    sequence = "\x1b[?2004h" if enabled else "\x1b[?2004l"
                    status = "on" if enabled else "off"
                    print(f"{sequence}Bracketed paste: {status}\r\n", end="", flush=True)
                if not select.select([fd], [], [], 0.1)[0]:
                    continue
                data = os.read(fd, 4096)
                if not data:
                    return
                capture.write(data)
        finally:
            termios.tcsetattr(fd, termios.TCSANOW, original)
            if enabled:
                print("\x1b[?2004l", end="", flush=True)


if __name__ == "__main__":
    main()
