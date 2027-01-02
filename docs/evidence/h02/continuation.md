# H02/H03: retained-history continuation prerequisite (#255)

**Result:** Pi 1.10.0 can start a **new** session from an isolated copy of a selected retained revision. Neither Pi 1.10.0 nor Core 0.1.23 exposes a documented exclusive-writer contract for resuming the **original** file. Keep exact-file resume disabled. This is local synthetic evidence, not H02/H03 product acceptance; Kelpi's saved-history browser and search remain read-only.

## Pinned interface inventory

| Interface | What it supports and what it does not prove |
| --- | --- |
| Pi [CLI](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/cli.md#sessions): `--session <path>`, `--resume`, `--continue`; Pi [RPC](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/rpc-commands.md#switch_session): `switch_session` | Reopen a session for use. H01 reopened a file whose owner the probe had already observed exit. No documented atomic acquire-if-unowned on the selected revision, held for the writing lifetime and honored by all Pi writers. No attempt was made to start a second writer in this probe. |
| Pi CLI: `--fork <path> --session-dir <destination>`; Pi [Sessions and Context](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/sessions.md) | Creates a new session in the chosen working directory. Pi takes a path, not a Kelpi host/root/revision token. Pass it a private, verified, complete snapshot by exact path; never resolve a header ID or pass the retained original. |
| Pi RPC `fork`/`clone`, corresponding interactive commands, and [SDK session operations](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/sdk.md#sessionmanager-api) | RPC/interactive fork and clone act on a process's already-loaded branch. Opening an arbitrary original just to invoke them would still need the missing ownership guarantee. The CLI fork can be given an isolated copy instead. No additional SDK protocol is needed for this fixture. |
| Core 0.1.23: `herdr-core --help` and `herdr-core schema` (OpenRPC) | `terminal.run` starts a program, `terminal.get`/`terminal.list` describe terminals, and `terminal.attach` attaches to a terminal. `machine.exec` and `file.*` are generic operations. None establishes a Pi retained-file writer lease. Core's terminal state says nothing about another Pi outside that terminal or an owner starting immediately after a lookup. |

Pi 1.10.0's [`forkFrom`](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/src/core/session-manager.ts#L1852-L1867) calls [`loadEntriesFromFile`](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/src/core/session-manager.ts#L619-L675). The loader skips malformed lines and can append a final newline to its input after recognizing a valid header. Directly forking an original can therefore write to it. The byte-for-byte result below is an observation about the complete staged fixtures, not a general read-only guarantee.

The missing contract for exact resume is upstream: a writer must atomically bind to the authorized file/revision and acquire exclusive ownership **at execution**, keep it while able to write, and fail closed on a different revision or an existing owner. All writers must honor it. A Kelpi-only lock, check for a PID, or fresh scan cannot supply it. Starting a new session from a snapshot instead needs Kelpi integration to bind selection and stage bytes; it does not need a lease on the source.

## Rerun and result

On Linux, with Python 3.11+, Core 0.1.23 on `PATH`, and the direct Pi 1.10.0 binary used by [H01](../h01/README.md):

```sh
python3 -B docs/evidence/h02/continuation.py \
  --pi /nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi
```

Adjust the path only to the same direct binary; the script verifies its SHA-256 before execution and checks both version strings. Core's CLI help and schema were inspected separately; the script calls only its version command and starts no Core server. Pi receives a temporary home, working directories and agent/config storage, not the caller's credentials or configuration. The script disables Pi discovery and startup networking (`--offline`) and sends only `get_state`, `get_messages` and fixture-only `set_session_name` commands. No prompt, provider call, SSH connection, Android device, or real history is used. Pi's warning about there being no models is expected. The script closes its own RPC processes, bounds their shutdown, and removes the temporary tree on exit.

Observed on Linux x86-64 with Python 3.14.10:

```text
Pi 1.10.0; hc 0.1.23
PASS: unterminated and malformed snapshots refused before staging or invoking Pi
PASS: duplicate ID and filename did not override host/root/path/revision; stale selection refused
PASS: ended and advancing live snapshots forked into new IDs; original bytes and revisions unchanged
PASS: later owner left alone; discarded receipt left one new artifact, no retry
```

- **Selection:** Two real Pi processes use files with identical names and header IDs but different roots and messages. The fixture rejects a wrong host, root, or filename before reading; even substituting the other root in the selection fails the original revision check. It compares the same metadata fields as the saved-history reader (device, inode, size, mtime and ctime). Renaming a live session through its owning process appends a record and makes the old selection fail. The host identity is a fixture stand-in, not an SSH test.
- **Snapshot:** After checking the selected revision before and after reading, the probe checks JSONL framing and the record envelopes for its linear v3 fixtures before staging the bytes in private scratch storage. The negative fixture uses current revisions of an unterminated file and then a file with a malformed terminated record; neither gets staged or passed to Pi. The live owner appends again after staging; the fork contains the selected records, not the later append. RPC confirms the child session ID, path and messages; the persisted records match the staged records. For these complete fixtures, staged inputs remain byte-for-byte unchanged. Each fork also preserves both originals' bytes and Kelpi revision tuples, measured immediately before the fork (after any intentional owner append) and again afterward. The revision check would catch a same-byte replacement that the byte comparison alone would miss. The child's `cwd` is the new directory and `parentSession` points to the staged file, **not** to the original. That path disappears on cleanup and is not durable provenance.
- **Execution and unknown result:** A late owner reopens the previously ended file and can write to it after selection; the read had reserved nothing. The fork still uses only the private snapshot and does not need to exclude this owner. In that separate attempt the probe discards the RPC reply on purpose. The verifier sees one new artifact in the destination and the original still intact, but that is not an acknowledgement to the caller. There is no retry, fallback, or retarget. This simulates reply loss, not actual SSH loss or crash recovery.

## Internal snapshot preparation (#257)

`SavedPiHistory.prepareContinuation` accepts the exact file revision returned by browse or search for the same explicitly approved root token and the same ready connection. The connection uses the saved profile ID and the existing pinned SSH opener. A reused path string, duplicate filename or header ID, or a new connection to the same profile does not transfer a selection. Preparation performs one read of the selected revision, not a scan, retry, or refresh. Browse and search do not prepare or retain snapshot bytes and require no additional transfers.

The existing descriptor-relative reader refuses symlinks and non-regular or multiply linked files, checks the exact device/inode/size/mtime/ctime revision before and after reading, and has a 15-second read deadline and a 4 MiB cap. Preparation also checks the returned length against the listed size. It requires complete UTF-8 JSONL with a final newline, no blank records or duplicate keys, at most 10,000 lines including the header, at most 1 Mi UTF-16 code units per line, and JSON nesting no deeper than 64. It accepts only a v3 session header, a non-empty unambiguous retained path, and the #255 record envelopes (`message` with an object, `session_info` with a string name, `thinking_level_change` with a string level). This checks envelopes, not the semantics of arbitrary Pi payloads or active branch position. Unsupported records and histories remain ineligible for preparation even when they can be browsed. Failure, cancellation, or loss of the ready connection before delivery yields no snapshot.

The caller receives only transient bytes (available as a defensive copy) and source provenance. Subsequent mutation of the original cannot alter those bytes. Kelpi does not log or persist them, reserve the original, or derive authority from its header. This boundary has no UI action, SSH write, staging, provider call, or Pi execution. JVM tests exercise synthetic selections through the production reader script, not an authenticated remote host or Android device. This is not H02/H03 end-to-end acceptance.

## Remaining integration

In a separately reviewed integration, offer an explicitly confirmed **Start new session from saved snapshot** action on the same verified saved host and approved root; it is not **Attach to live session** or **Resume in place**. Keep the existing connection, directory, file and exact revision authoritative until the validated bytes have been copied into private, isolated storage. Reject a changed selection before staging; do not silently refresh it. After successful staging, the selected bytes are the input, not whatever the original contains at launch time. Use an independently authorized working directory and a distinct output identity/location; do not take launch authority from the session header or expand to another host or Space. Keep source provenance separate from Pi's temporary `parentSession` path. An unconfirmed launch must not automatically replay; show the uncertainty and reconcile only the original attempt before suggesting another action.

Don't guess a branch for an ambiguous file or label a retained path as the last active position. Arbitrary-history compatibility, private host staging and cleanup, independently authorized launch and destination isolation, launch acknowledgement, authenticated remote integration, and Android product validation remain unproven. No W02/W03 permission is granted here.
