# H01: retained history and resume on a local host

**Observed**, Linux x86-64, Pi 1.10.0 and herdr-core 0.1.23. This probes only disposable synthetic files and processes on the local host. It is not evidence of live structured attach or a complete history browser.

## Rerun

```sh
python3 docs/evidence/h01/probe.py
```

Requires Python 3, Linux `/proc`, and `herdr-core` 0.1.23 on PATH. The probe checks the hash of the direct Pi 1.10.0 executable at `/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi` and rejects different versions. It constructs two version-3 JSONL files with synthetic user messages in two explicitly configured temporary roots. It starts and cleanly ends a real Pi RPC process on one; it opens the other in a real interactive Pi under an isolated Core. It enumerates only those roots and reads the files, compares the live header ID with `/session`, then reopens **only the ended file** in a new RPC process and checks `get_state` and `get_messages`. It checks the live Pi PID and Linux start ticks remain the same. The ended fixture is synthetic, not a conversation produced by model traffic. The subprocess environment isolates home, Pi agent directory, Core socket and XDG directories, disables discovery and startup networking, and passes no inherited credentials. Cleanup stops only the isolated Core and removes the temporary directory.

Two consecutive runs passed after fixing a startup race in which Core initially returned a null status. One run:

```text
PASS: enumerated two configured roots; read synthetic live and ended messages
PASS: live /session ID matched retained header; original PID and start ticks unchanged
PASS: ended RPC process exited; a new RPC process reopened its path, ID and message
live PID=2271945; ended PID=2271867; resumed PID=2272706
```

## Interpretation and limits

- A retained file's header ID and path identify the selected fixture across process exit and reopen. Scope the selection to the host and configured root/path as well as the header ID: custom IDs and copies can collide. A PID is process identity, not conversation identity. The resumed PID differs from both the ended and live processes; reopening history is **not live attachment**.
- The probe knows which process owns each fixture because it launches and waits for it. A production browser cannot infer that a file is safe to resume merely from its presence or a stale PID. No general ownership check, lock, or race-free exclusion protocol is established here. Do not start another writer on a file that a live Pi may own.
- Reading the live file here happened while the process was idle. Concurrent appends, incomplete JSONL records, rotation, permissions, symlinks, arbitrary directory layouts and large files are not tested. The last on-disk record is not necessarily the live branch pointer. Files without retained history, including `--no-session`, cannot be discovered this way.
- The root list is supplied by this probe, not discovered from real Pi configuration. No real history, credentials, model traffic, SSH, Android, search, branch switching, or second-writer safety was tested. Do not generalize this local scan to unknown roots. Search latency and traffic remain H02 work.

Interfaces: pinned Pi [session format](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/session-format.md), [RPC](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/rpc.md), and P01's pinned Core CLI fixture. Pi's `--session` and `--session-dir` are documented by `pi --help`; RPC runs a new process. File enumeration here is ordinary local filesystem access, not a Core discovery API.
