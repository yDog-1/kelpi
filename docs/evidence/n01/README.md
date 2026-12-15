# N01: Core status and reconnect evidence

N01 needs P01. This probe exercises Core terminal status with Pi 1.10.0 and herdr-core 0.1.23, the versions pinned in [P01](../p01/README.md). It records the baseline signals and a disconnect gap. It does not test a Pi bridge or an Android notification.

## Run

On Linux with Python 3 and herdr-core 0.1.23 on `PATH`, the script uses the direct Pi 1.10.0 executable at `/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi`.

```sh
python3 docs/evidence/n01/probe.py
```

The script verifies the Pi executable hash, uses a scrubbed environment, rejects other versions, and refuses optimized Python, which disables its assertions. It creates a temporary home, explicit Core socket, session, and agent configuration. Pi uses a temporary extension for a standard confirmation and a loopback model fixture for a successful response and an HTTP 400 error. All prompts and credentials are synthetic. Core and the fixture are stopped when the probe exits; the temporary directory is removed.

## Observed

Two consecutive runs on Linux x86-64 with the pinned versions produced:

```text
Pi: idle → blocked → idle; working → done; working → error; live finished exit 0
Gap: witness saw error → done; reconnect snapshot was done; no error replay before finished
```

| Scenario | Observation | Limit |
| --- | --- | --- |
| Completion | Interactive Pi reported `working` then `done` after the loopback response. | `done` is a status, not proof of semantic task success. |
| Input wait | A standard confirmation reported `blocked`, `app=pi`, `kind=permission` and the synthetic title. Escape returned it to `idle`. | This covers one confirmation, not every input wait. |
| Error interruption | The loopback HTTP 400 produced `working` then `error`, including the fixture error. | This does not classify every failure. |
| Program exit | The same live subscription received Pi's `finished` event with exit code 0. | Process exit does not imply task completion. |
| Disconnect gap | A synthetic terminal emitted `blocked`, then `error` and `done` while the first subscriber was disconnected. An independent online subscriber saw both gap statuses. A fresh subscription returned a `done` snapshot, and subsequent events through exit did not replay `error`. | This tests local Core connections, not SSH or an event racing with resubscription. The snapshot gives current status, not transition history. |

A client cannot infer from the final `done` snapshot that no error occurred during the gap. Pi bridge events may be needed where terminal status is ambiguous. The probe does not establish background delivery or recovery of missed notifications.
