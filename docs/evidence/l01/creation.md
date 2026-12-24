# L01: document creation and stale desktop edit

This probe uses the public Core JSON-RPC socket and Herdr App CLI. It does not run Kelpi. It tests an ordered desktop rename followed by a stale document write and a separate diagnostic creation using the fresh version.

## Rerun

Use Linux with user, mount, PID and network namespaces enabled; Core `hc` 0.1.23; Herdr App 0.1.21; Bash, Python 3, `unshare`, `mount`, `ip`, and Xvfb on `PATH`. The script rejects other Core or Herdr App versions. The worktree must be outside `/tmp`, which is replaced inside the namespace. From the worktree:

```bash
export PATH="/path/to/xvfb/bin:$PATH"  # Replace with the directory containing Xvfb.
bash "$(git rev-parse --show-toplevel)/docs/evidence/l01/creation.sh"
```

The script checks PID, mount and network namespace separation, PID 1, loopback as the only interface, and empty IPv4 and IPv6 routes before binding a fresh scratch directory over `/tmp`. It verifies fresh private socket paths before starting Core, uses isolated homes, and disables Xvfb TCP. It stops rather than using a preexisting Core if isolation fails. Output contains generated IDs and may contain the local machine name; keep raw output local and review it before sharing.

A real desktop `space.new` creates the original Space. A distinct, unplaced disposable terminal is started. The script reads the layout, performs a real `space.rename`, and submits a stale `doc.set` that would create another Space. After checking the conflict and the unchanged complete document, it builds a new Space from the desktop-produced shape, with fresh Space, tab and pane IDs and the distinct terminal. It writes against the freshly read version and verifies that all unrelated document content is unchanged. This fresh-value write is **diagnostic only**: product behavior must surface the conflict, not automatically retry it.

## Observed result

In the successful run, Core 0.1.23 and Herdr App 0.1.21 started with empty terminal and machine lists. The desktop rename returned `{"ok": true}` and advanced the document from version 1 to 2. The stale write returned exactly:

```json
{"error":{"code":-32000,"data":{"hint":"read doc.get and retry with its version","kind":"conflict"},"message":"document \"herdr-app\" is at version 2, not 1"},"id":1,"jsonrpc":"2.0"}
```

The next `doc.get` matched the entire renamed version 2 document. The diagnostic fresh-value write returned exactly `{"id":1,"jsonrpc":"2.0","result":{"version":3}}`; the subsequent document contained the new Space and preserved all unrelated content.

After each matching document read, the script sampled the already-running desktop's `herdr-app ls` nine times, with 0.25 seconds between samples. Presence of the new Space was `[false, false, true, true, true, true, true, true, true]`: it was initially absent but appeared during the bounded observation. After desktop restart, programmatic checks matched the exact created Space, tab, pane and terminal IDs, and the original Space ID, in `herdr-app ls`. These are CLI and document observations, **not visual UI evidence**. The window's visible identity, selection and terminal rendering remain unverified. The probe did not test a later desktop write after creation. The test does not establish a general layout schema or safe automatic merging of arbitrary concurrent edits.

The successful run used no preexisting Core or desktop and collected no credentials, terminal output, or screenshots. Both desktop processes exited, `herdr-app status` failed after each exit, the Core socket was removed, Xvfb exited, the PID namespace ended, and the scratch directory was removed.

Earlier attempts included an incorrect empty-list assertion, an intermediate clone reusing the original terminal, and a bounded-observation attempt that incorrectly asserted continued absence; the last failed when the new Space appeared. The successful run above uses the distinct terminal and records presence without assuming absence.
