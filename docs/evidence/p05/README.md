# P05: disposable Pi bridge over SSH

The fixture exercises the original interactive Pi process using a startup-loaded extension, a private Unix socket, and a forced SSH helper. This is feasibility evidence, not a production bridge. The bridge keeps one bounded run in Pi memory. It does not survive a Pi restart, support a second prompt in the same process, persist a journal, or implement production authentication and authorization. It caps retained response text at 65,536 UTF-16 code units. No production host, session, credential, or model is used.

## Rerun

On Linux, put `herdr-core` 0.1.23, OpenSSH server and client, `ssh-keygen`, and Python 3 on `PATH`. The probe verifies Pi 1.10.0 at the pinned direct Nix store path and checks its SHA-256. It does not invoke Pi from `PATH`. The temporary SSH server pins its generated host key. The Pi process has a sterile home and agent directory, resource discovery disabled, `--no-tools`, and a synthetic loopback model provider.

```sh
python3 docs/evidence/p05/probe.py --complete
python3 docs/evidence/p05/probe.py
python3 docs/evidence/p05/probe.py --stream-drop
python3 docs/evidence/p05/probe.py --observer
python3 docs/evidence/p05/probe.py --stream-drop --observer
```

Each command creates a separate temporary Core, Pi session, SSH server, keys, and model. The seeded session has a nonempty branch. The probe checks PID, Linux start ticks, session ID and current leaf in Pi before a prompt. The recovery cases first submit a wrong leaf and assert rejection before any model call. After recovery, a separate identity request checks the original PID, start ticks and session ID. The session file and model count show exactly one new user entry and one model request.

For the lost acknowledgment, the helper reads `accepted` into a local marker without forwarding it. The caller checks that SSH received no bytes, kills SSH, and releases the helper barrier. A fresh SSH helper requests only status until the full response is settled. For the mid-stream drop, the synthetic provider holds its second delta until the SSH caller receives the first and kills the connection. A fresh status request recovers the full response without replay. The observer runs in a separate Core CLI process and PTY. It receives the same `/session` display and remains attached through recovery.

## Fixture-level P05 acceptance

The five commands above exited zero. The complete run printed both `synthetic ` and `loopback response` as separate deltas, followed by the full settled text. The recovery runs printed:

```text
PASS lost ACK, SSH received nothing: fresh status recovered full response; one model call and one new user entry
PASS mid-stream drop after first delta: fresh status recovered full response; one model call and one new user entry
PASS independent observer received /session and remained attached through recovery
```

Both recovery scenarios passed again with the observer. An earlier fixture revision asserted the seeded user entry remained the leaf. Pi added a subsequent entry at startup, so the probe now checks the actual nonempty leaf rather than assuming its ID.

The checks do not establish production safety, arbitrary host compatibility, recovery after Pi exits, multiple concurrent runs, long response handling, or Android behavior.
