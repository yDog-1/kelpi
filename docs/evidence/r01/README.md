# R01 host relay check

This historical check covers the [relay](kelpi-relay), not the current [SSH host setup](../../../host/README.md) or the Android release gate. It runs the installed helper as an OpenSSH forced command with a real Core and Pi, an in-process bridge, and a synthetic model. It does not use an Android device, an existing Core instance, or a real key or model provider.

For a longer historical operator session, see [Run the persistent R01 host fixture](persistent-host.md). For the current app, see [Verify Core without the relay](relay-free-core.md) and [Verify Pi chat without the relay](relay-free-pi.md).

## Run

Use a disposable x86-64 Linux environment with `hc` 0.1.23, OpenSSH (`ssh`, `sshd`, `ssh-keygen`), Python 3, and the [pinned Pi 1.10.0 executable](../s02/probe.py) provisioned at the path in that probe. OpenSSH must be able to start a loopback server as the current account.

```sh
PYTHONDONTWRITEBYTECODE=1 timeout 100 docs/evidence/r01/check-host.py
```

The check creates a fresh `/tmp/kelpi-r01-*` directory and builds an isolated Core environment from scratch. After Core bootstrap, it checks ownership, Unix socket type, and the server PID returned by Linux peer credentials before issuing Core CLI commands. It starts two real Pi terminals, only one with the bridge. The check stops its own processes and removes its scratch files on normal completion or a failed assertion. Do not run Core commands separately against a default socket.

## Result

Passed on x86-64 NixOS with Python 3.14.10, OpenSSH 10.6p2, and the pinned Pi 1.10.0 build. The Core 0.1.23 executable SHA-256 was `1df105d8412000d9747d832a172080c71c11aa7275a0abfb93a505c1aec1cfbe`.

- With the pinned SSH host key, framed `terminal.list` returned both live terminals, `terminal.get` returned the configured terminal's PID, and `terminal.attach` opened a channel to the unconfigured terminal. The check covers `hc connect` and the older `kelpi-s05-core` through the forced command. A changed host key and compound commands are rejected.
- An absent Pi mapping, a live Core terminal with a different PID, and a missing Pi socket each refused structured identity and prompt submission. Both terminals remained visible in Core. The model saw no calls.
- With matching identity, stale start ticks and a wrong session ID each refused the prompt. The correct identity streamed a response. A new SSH command read the same settlement by its original token without a second model call.
- An absent configured Core socket failed even though the process environment named the live fixture socket in `HC_SOCKET`.

This run does not prove Android release wiring, terminal rendering, two-client coexistence, recovery after a real network interruption, or SSH key storage. The synthetic model tests the relay path, not provider compatibility.
