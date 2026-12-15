# P01: interactive Pi and second Core observer

**PASS**, local Linux x86-64, 2026-12-15. Pi **1.10.0** and herdr-core **0.1.23** (`hc 0.1.23`) are the pinned versions; the probe rejects any other version. The observed binaries were Nix store `/nix/store/li4nyc27bvhpgfva80q5ndfhd81brdhv-pi/bin/pi` (launcher SHA-256 `f919b39f11a122c35265828972864f33d130f109df9710d1ea2dae330aa36524`) and `/nix/store/2k6wivdphwnlliai1df0csgx96syiljw-herdr-core-0.1.23/bin/herdr-core` (SHA-256 `1df105d8412000d9747d832a172080c71c11aa7275a0abfb93a505c1aec1cfbe`). These are version checks, not a dependency installer or a portable binary pin.

## Rerun

On Linux with Python 3 and the pinned `pi` and `herdr-core` on PATH:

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
