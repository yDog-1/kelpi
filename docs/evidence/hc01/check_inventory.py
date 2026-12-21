#!/usr/bin/env python3
"""Compare an HC01 Markdown inventory with the local hc schema.

Usage: python3 check_inventory.py INVENTORY.md [HC_EXECUTABLE]
Only `hc --version` and `hc schema` are run; no daemon is contacted.
"""

import json
import re
import subprocess
import sys
from collections import Counter
from pathlib import Path


def inventory_ids(text):
    lines = text.splitlines()
    ids = []
    in_table = False
    for index, line in enumerate(lines):
        stripped = line.strip()
        if not stripped:
            in_table = False
            continue
        if not in_table and "|" not in stripped:
            continue
        cells = [cell.strip() for cell in re.sub(r"^\||\|$", "", stripped).split("|")]
        if not in_table and all(re.fullmatch(r":?-{3,}:?", cell) for cell in cells):
            if index == 0 or "|" not in lines[index - 1]:
                raise ValueError("inventory table has no header")
            in_table = True
            continue
        if in_table:
            match = re.fullmatch(r"`([^`\s|]+)`", cells[0])
            if not match:
                raise ValueError(f"inventory line {index + 1}: first cell must be a backtick-quoted RPC ID")
            ids.append(match.group(1))
    if not ids:
        raise ValueError("inventory has no RPC rows")
    return ids


def schema_ids(text):
    try:
        schema = json.loads(text)
    except json.JSONDecodeError as exc:
        raise ValueError(f"malformed schema JSON: {exc}") from exc
    if not isinstance(schema, dict) or not isinstance(schema.get("methods"), list) or not schema["methods"]:
        raise ValueError("malformed schema: expected a nonempty methods list")
    names = []
    for method in schema["methods"]:
        if not isinstance(method, dict) or not isinstance(method.get("name"), str) or not method["name"] or method["name"].strip() != method["name"]:
            raise ValueError("malformed schema: each method needs a nonempty name")
        names.append(method["name"])
    if len(set(names)) != len(names):
        raise ValueError("malformed schema: duplicate method names")
    return set(names)


def main():
    if len(sys.argv) not in (2, 3):
        raise ValueError("usage: check_inventory.py INVENTORY.md [HC_EXECUTABLE]")
    path = Path(sys.argv[1])
    core = sys.argv[2] if len(sys.argv) == 3 else "hc"
    inventory = inventory_ids(path.read_text(encoding="utf-8"))
    version = subprocess.run([core, "--version"], check=True, capture_output=True, text=True, timeout=10).stdout.strip()
    if version != "hc 0.1.23":
        raise ValueError(f"expected hc 0.1.23, got {version!r}")
    schema = schema_ids(subprocess.run([core, "schema"], check=True, capture_output=True, text=True, timeout=10).stdout)
    counts = Counter(inventory)
    problems = []
    for label, names in (("duplicate", {name for name, count in counts.items() if count > 1}),
                         ("missing", schema - counts.keys()), ("extra", counts.keys() - schema)):
        if names:
            problems.append(f"{label} RPCs: {', '.join(sorted(names))}")
    if problems:
        raise ValueError("; ".join(problems))
    print(f"Inventory matches hc 0.1.23 schema ({len(schema)} RPCs).")


if __name__ == "__main__":
    try:
        main()
    except (OSError, UnicodeError, ValueError, subprocess.SubprocessError) as exc:
        print(f"HC01 inventory check failed: {exc}", file=sys.stderr)
        sys.exit(1)
