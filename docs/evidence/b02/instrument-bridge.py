#!/usr/bin/env python3
"""Print a bridge copy with the B02 dispatch audit for the disposable W01 guest."""

import argparse
from pathlib import Path


IMPORT = 'import { chmodSync, lstatSync, mkdirSync, readFileSync, unlinkSync } from "node:fs";'
ANCHOR = '        if (request.op === "identity") {'
HOOK = '''        if (request.op === "prompt-v4" || request.op === "status") {
          appendFileSync("/home/w01/.w01-stale-send/request-ops", request.op + "\\n", { mode: 0o600 });
        }
'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bridge_source', type=Path)
    args = parser.parse_args()
    source = args.bridge_source.read_text()
    if source.count(IMPORT) != 1 or source.count(ANCHOR) != 1:
        parser.error('expected one filesystem import and one identity dispatch point in the bridge source')
    print(source.replace(IMPORT, IMPORT.replace('{ ', '{ appendFileSync, ')).replace(ANCHOR, HOOK + ANCHOR), end='')


if __name__ == '__main__':
    main()
