#!/usr/bin/env python3
"""Classify a bounded, content-free bridge operation audit."""

import argparse
import sys
from pathlib import Path


def classify(path, complete):
    try:
        raw = Path(path).read_bytes()
    except OSError:
        return "UNVERIFIED", None

    lines = raw.splitlines(keepends=True)
    if any(line not in (b"prompt-v4\n", b"status\n") for line in lines):
        return "UNVERIFIED", None

    prompts = lines.count(b"prompt-v4\n")
    statuses = lines.count(b"status\n")
    if prompts > 1:
        return "FAIL", (prompts, statuses)
    if not complete or prompts != 1:
        return "UNVERIFIED", (prompts, statuses)
    return "PASS", (prompts, statuses)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operations", type=Path)
    parser.add_argument("--attest-complete", action="store_true")
    args = parser.parse_args()
    result, counts = classify(args.operations, args.attest_complete)
    print(result)
    if counts is not None:
        print(f"prompt-v4: {counts[0]}; status: {counts[1]}")
    print("Scope: bridge dispatch audit only; completeness is not independently proven.")
    return {"PASS": 0, "FAIL": 1, "UNVERIFIED": 2}[result]


if __name__ == "__main__":
    sys.exit(main())
