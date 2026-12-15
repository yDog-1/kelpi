# P01: interactive Pi and second Core observer

**Pass** on Linux x86-64, 2026-12-15, with Pi **1.10.0** and herdr-core **0.1.23** (`hc 0.1.23`). The probe checks both versions and verifies the SHA-256 of the direct Pi executable at `/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi`. It does not use `pi` from `PATH`, where a launcher can load credentials despite a clean environment. The probe does not install dependencies.

## Rerun

On Linux with Python 3, the direct Pi executable above, and `herdr-core` 0.1.23 on `PATH`:

```sh
python3 docs/evidence/p01/probe.py
```

The probe creates a private temporary home, Core socket, state, Pi agent directory and session path outside Kelpi. It clears inherited credentials and Pi/Core configuration, disables Pi resource discovery and startup network operations, and sends only the local `/session` command. No model request or production session is used. It starts Pi in Core's PTY, reads Pi's own session information, then starts a **second Core CLI process** with `attach --observe` in a separate PTY. It checks the observer actually received the same session ID while the original Pi PID and Linux process start ticks remained unchanged. Finally it stops that isolated Core and removes the temporary directory. No existing Core is addressed or stopped. The session ID is Pi's in-memory ID: with no conversation messages, Pi need not create a session file.

## Observed output

Two consecutive runs exited 0; one produced:

```text
versions: Pi 1.10.0; herdr-core hc 0.1.23
Core terminal: t1; Pi PID: 1639581; Linux start ticks: 16523616
Pi /session ID: 01a278fc-ca32-73fa-ae77-7ec52ecfaa89; name: kelpi-p01
PASS: independent --observe attach received the same Session Info and ID
PASS: original PID and start ticks unchanged while observer attached
```

All identifiers above belong to the disposable run. The second run also passed with a different PID and session ID. Checks after cleanup found neither Pi process alive. An earlier iteration timed out because `wait --output` could miss an already-rendered screen; another encountered Core's foreground metadata before it was populated. The retained probe checks the current screen and waits for idle foreground metadata instead.

This demonstrates local read-only terminal coexistence for P01, not SSH, structured chat, prompt delivery, response streaming, reconnection, saved history, or Android. Those remain separate roadmap checks.
