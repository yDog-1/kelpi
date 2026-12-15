# P04: local Pi extension lifecycle probe

Two credential-free reruns passed on Pi 1.10.0 and herdr-core 0.1.23. The probe compares startup installation with operator-assisted `/reload` in an idle interactive session. It is a local lifecycle fixture, not a chat bridge or an SSH/reconnect test.

## Run safely

Run `python3 docs/evidence/p04/probe.py` on Linux x86-64 with `herdr-core` 0.1.23 on PATH. The script pins the direct Pi executable at `/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0/bin/pi` and verifies its SHA-256 is `55b700996ae5b4c6bc4e6f24dfe85a02326198b49d9b3b69fec1231eaeb6e6a4` before execution. A different installation requires a reviewed pin update. Do not substitute a PATH wrapper: launchers can inject credentials or configuration even when the caller scrubs its environment.

Before starting either executable, the script installs an inherited Linux seccomp filter that denies non-Unix sockets opened through the native x86-64 `socket` system call. It checks that an IPv4 socket is denied. It fails closed if the filter cannot be installed. Each case uses a fresh private temporary home, agent directory, working directory, Core server and session, with an explicit minimal environment. Pi runs with `--offline` and an explicitly selected `p04-local/p04-synthetic` provider pointing to `http://127.0.0.1:1/v1` with a dummy key. The probe verifies the model name appears in the terminal. It submits no model prompt; no model server is needed. The socket filter also applies to Core and Pi children. This is a defense for this trusted fixture, not a general sandbox against hostile code or inherited network descriptors.

Core's `send` enters `/session` and `/reload` in Pi's PTY as a controlled stand-in for an operator. No automatic production reload is proposed. The fixture listens only on a Unix socket in the private temporary directory and returns its process and session IDs. It is not hardened for production.

## What is checked

Both cases install `sentinel.ts` before startup in Pi's auto-discovered `<agent-dir>/extensions/*.ts` directory. The startup case installs the bridge before Pi launches. The reload case starts without it, copies it into that directory, checks that no socket appeared, and submits `/reload` while idle. The sentinel records shutdown and restart on reload, showing that the existing extension runtime is replaced too. Users must decide when a reload is safe; busy sessions, dialogs and third-party extension side effects were not tested.

The probe compares the session ID shown by `/session` to the bridge's structured response and checks the PID and Linux process start ticks before and after another idle `/reload`. It checks shutdown and restart events, socket rebinding, and removal on SIGTERM. It waits for Pi to exit or become a zombie, stops the isolated Core server and checks its peer process has exited or become a zombie. Temporary directories are removed afterward. This exercises normal signal cleanup, not crash recovery or stale-socket handling.

## Reruns

Two independent invocations of the current `probe.py` passed. Disposable identifiers are shown so the observations can be distinguished.

```text
run 1: startup PID 2348666, session 01a27933-6283-74e7-a04a-808d75cf98c9
run 1: reload  PID 2351512, session 01a27933-9348-77f6-b25d-c99a3bfcd4a3
run 2: startup PID 2354592, session 01a27933-e5e4-7087-b1eb-9d3ffc1642c7
run 2: reload  PID 2355935, session 01a27934-1486-7472-93bc-bc9333b8082c
```

In all four cases the bridge identity matched `/session`; the bridge started, shut down for reload, restarted, and shut down for quit. Its socket rebound and was removed. In both reload-install cases, the sentinel recorded startup, reload shutdown and reload startup. Both runs reported `PASS: both local fixture paths` after both isolated Core servers exited.

These observations establish structured local identity access from code in the original interactive Pi and the tested installation and lifecycle behavior. They do not establish branch identity, structured input, response streaming, SSH transport, connection-loss recovery, no-replay semantics, another viewer, Android or P05. A production bridge needs a separately designed authenticated interface and lifecycle handling.
