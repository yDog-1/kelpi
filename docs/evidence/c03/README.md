# C03: custom extension UI evidence

This is bounded evidence for one terminal-only operation, not completion of C03 or Pi operation parity. A synthetic interactive Pi extension opens a custom UI; a Core terminal client sees its screen and sends the key that completes it. The original process records the callback and current session ID. The host-only probe does not exercise Android, SSH, a model request, or chat. The Android replay is documented below.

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

## Android replay

Do not use Android or ADB until the operator grants an exclusive private emulator lease. `replay.py` prepares a single custom-UI case using the S05 APK, private emulator lease, SSH fixture, cleanup, and artifact checks. Follow the prerequisites and safety instructions in [S05](../s05/README.md), including a disposable host, fresh private AVD, and an isolated empty ADB server. Use the S05 command shown there, replacing `docs/evidence/s05/replay.py` with `docs/evidence/c03/replay.py` and choosing a new output directory. Do not pass `--mode`. The runner stages the existing C03 extension alongside the S02 bridge, opens the selected session's terminal, types `/c03` and `x`, checks the callback and original process/session identity, then returns to chat. It saves `custom-ui.png` and, on failure, `failure.png`.

The screen assertion reads Core's terminal buffer, not Android pixels. Android rendering is asynchronous, so inspect `custom-ui.png` to determine whether the prompt is visible. A driver pass alone does not prove Android rendering. The runner attempts `z` before `x` and checks that no callback occurred and that the Core screen still contains the prompt. This does not independently prove that `z` reached Pi. The callback is fixture-side evidence of input delivery, not proof of general chat support.

Run the host-only tests without Android or ADB (requires the S05 host fixture prerequisites, including pinned Pi, `hc` 0.1.23 and `sshd`):

```sh
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s docs/evidence/c03 -p 'test_*.py' -v
```

The live test starts the combined C03/S05 fixture, checks both extensions' identities, and sends `/c03` and `x` through Core to verify the generated wrapper loads and the callback completes. It starts the fixture's local SSH server but does not drive it. The other tests simulate the device and fixture. None validates the APK, emulator, Android SSH path, or Android rendering. S05's own host-only tests cover its lease and cleanup behavior separately.

### Observed Android run

On an exclusively leased private API 36 x86-64 emulator, the author ran the offline-built S05 APK with an isolated nondefault ADB server. The [captured screen](android-custom-ui.png) visibly shows the C03 prompt in the Android terminal. After a `z` input attempt, no callback was recorded and the Core screen still showed the prompt. Android then sent `x`; the fixture recorded exactly one `completed-x` callback with the original Pi PID and session ID. The driver checked the Core address, PID, and start ticks before and after, and returned to the selected chat. See the [run record](android-run.txt) for artifact hashes, cleanup, and limits.

## Android and remaining coverage

[S05](../s05/README.md) previously tested Android chat-to-terminal switching and terminal input for its own fixture; it did **not** test this custom UI. S05's chat composer and reconnect path do not establish a chat action for arbitrary terminal operations. The [S02 bridge](../s02/bridge.ts) submits its structured prompt with `pi.sendMessage` using a custom message type and `triggerTurn`; that is not evidence that a slash command or custom UI key can be invoked from chat. The Android replay above covers only the C03 component and key.

Custom extension UI remains terminal-only under the [inventory](../p02/inventory.md). Other inventory items—including model and thinking changes, session and branch operations, compaction, retry, queue, steer, abort, bash, settings, slash commands generally, and extension reload—were not tested here. No chat parity or broader supported-version claim follows from this probe.
