# C03: host-only custom extension UI probe

This is bounded evidence for one terminal-only operation, not completion of C03 or Pi operation parity. A synthetic interactive Pi extension opens a custom UI; a Core terminal client sees its screen and sends the key that completes it. The original process records the callback and current session ID. No Android app, SSH connection, model request, or chat action is exercised here.

## Reproduce

On Linux x86-64 with Python 3 and `herdr-core` 0.1.23 on `PATH`, run:

```sh
python3 docs/evidence/c03/probe.py
```

The script requires the pinned Pi 1.10.0 executable at the absolute Nix store path in the script and checks its executable hash and version. It uses a private temporary home, Core socket, agent directory and synthetic session. Pi starts offline with a dummy synthetic provider, tools and resource discovery disabled. An inherited seccomp filter denies non-Unix sockets and the script checks IPv4 denial; this is defense in depth for trusted fixtures, not a general network sandbox. No keys or network service are used. The private Core server is stopped and the temporary directory removed on exit.

The driver checks the original PID and Linux start ticks, opens `/session`, and verifies an independent Core observer received the session screen and ID. It opens `/c03` through Core, waits for the custom UI screen via `hc read`, verifies no callback has occurred, then sends `x` via Core terminal input. The callback records its result, process PID and **current** session ID after the UI completes; the driver checks those against the original identity, that exactly one result exists at that point, and that the observer is still running. The observer's continued attachment does not establish that it received the custom screen or callback. The callback file is a private fixture assertion, not a transport available to Kelpi.

## Observed runs

Two consecutive runs of the final fixture exited zero:

```text
PASS custom UI rendered, x completed callback once; PID 1217459, start ticks 18882070, session 01a27a64-a946-71fa-87dc-b074dbe3318f; observer remained attached
PASS custom UI rendered, x completed callback once; PID 1220291, start ticks 18883377, session 01a27a64-dcce-71d1-ab05-9932ffbb9d68; observer remained attached
```

IDs and content are disposable synthetic values. This verifies a single custom component, key, Core CLI path and pinned Pi version. It does not verify arbitrary custom interfaces, resizing, disconnect, input from multiple active clients, or actual rendering in Kelpi's terminal view.

## Android and remaining coverage

[S05](../s05/README.md) previously tested Android chat-to-terminal switching and terminal input for its own fixture; it did **not** test this custom UI. S05's chat composer and reconnect path do not establish a chat action for arbitrary terminal operations. The [S02 bridge](../s02/bridge.ts) submits its structured prompt with `pi.sendMessage` using a custom message type and `triggerTurn`; that is not evidence that a slash command or custom UI key can be invoked from chat. No new Android run is claimed.

Custom extension UI remains terminal-only under the [inventory](../p02/inventory.md). Other inventory items—including model and thinking changes, session and branch operations, compaction, retry, queue, steer, abort, bash, settings, slash commands generally, and extension reload—were not tested here. No chat parity or broader supported-version claim follows from this probe.
