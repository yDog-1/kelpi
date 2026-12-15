# C01: read-only dialog lifecycle mapping

The fixture maps the original interactive Pi process's standard dialog notifications to an open span and a closed span. It does not expose answer or cancel actions. A bare end maps to `{"state": "closed"}`. It has no dialog ID or outcome, and does not claim another client resolved it.

## Run

On Linux x86-64, with Python 3, herdr-core 0.1.23 on `PATH`, and the pinned Pi 1.10.0 executable used by [P06](../p06/README.md), run:

```sh
python3 -m unittest discover -s docs/evidence/c01 -p 'test*.py' -v
python3 docs/evidence/c01/probe.py
```

The probe checks the Pi executable hash and both versions. It creates a private temporary Core socket, home, agent directory, and synthetic session. Pi runs inside Core with a dummy loopback provider, offline mode, no tools, and resource discovery disabled. No model prompt is sent. As in P06, an inherited seccomp filter denies non-Unix sockets through the native x86-64 socket system call, and the probe checks IPv4 denial. This is defense in depth for trusted fixtures, not a general network sandbox. The Core server, Pi, and observer inherit the filter. The probe stops its private Core and removes the temporary directory.

The observer extension writes Pi's unmodified notifications to a local fixture JSONL file, with a separately recorded process PID. That file is fixture transport. The herdr observer does not receive these structured notifications, and the file is not a supported app transport. The Python mapping consumes those actual notifications. A separate herdr CLI process attaches with `attach --observe` and receives Pi's `/session` screen and the same session ID. That proves terminal coexistence, not structured event delivery through herdr. The probe uses terminal screen text to synchronize the driver, never to derive mapped state.

The driver opens select, input, and confirm and answers and cancels each through Core terminal input. It checks the extension callback result and the exact notifications, maps each notification, and verifies the original PID and Linux start ticks while the observer remains attached. For every kind it asserts that answer and cancellation have identical start and end event objects. The fixture's callback records are test evidence only and are not input to the mapping.

## Observed runs

Two consecutive runs exited 0. One run produced:

```text
select enter: callback 'Alpha'; mapped open then closed
select esc: callback None; mapped open then closed
input answer: callback 'hello p06'; mapped open then closed
input esc: callback None; mapped open then closed
confirm enter: callback True; mapped open then closed
confirm esc: callback False; mapped open then closed
PASS observer saw session 01a279ec-7136-73ba-be17-1d5ec749a297; original PID 139356, start ticks 18094177; answer/cancel events identical
```

All values and identities are synthetic and disposable. No matching fixture process remained after the two runs.

## Limits

Pi documents these notifications as best-effort and not awaited. Nested or overlapping prompts coalesce into an outer waiting span. A client can miss events or attach while a prompt is already open. The mapping is not a pending-dialog registry and cannot correlate a particular end with a particular start. A close does not distinguish an answer, cancellation, or resolution by another client. Confirm cancellation and a negative answer also have the same callback value. The fixture does not test nested prompts, reconnect, Android, SSH, custom dialogs, or a production bridge. It does not establish a structured resolver. Keep dialogs in the terminal. See [P06](../p06/README.md) for the upstream interface needed to support actions.
