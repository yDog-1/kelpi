# S07 manual host fixture

This fixture starts a private Core server, two interactive Pi processes, a synthetic streaming model, and a key-only SSH endpoint. It does not drive Android. Build the prototype from the same checkout so the app and bridge both use the S07 v4 protocol.

Use a disposable host and the private emulator described in [S06](../s06/README.md). Do not use a real credential or a production host. The fixture requires the pinned Pi and `hc` versions, Python, `sshd`, and `ssh-keygen` described there. Build and install the S06 prototype from the S07 integration checkout and stage the generated key and configuration using the S06 instructions.

## Start

In a private terminal from the integration checkout, run:

```sh
HOST_DIR=$(mktemp -d)
python3 -B docs/evidence/s07/serve.py > "$HOST_DIR/host.json" &
HOST_PID=$!
```

Wait until `host.json` contains a JSON object. If the process exits, resolve its error before continuing. Record `root`, `port`, `user`, `clientKey`, `hostKey`, `wrongKey`, `structuredTerminal`, `fallbackTerminal`, `pid`, `startTicks`, `sessionId`, `core`, and `coreSocket`. `root` is private temporary evidence and disappears on cleanup. The endpoint binds loopback. Use `10.0.2.2` on a standard emulator. If the emulator cannot reach that address, use `device reverse --no-rebind "tcp:$PORT" "tcp:$PORT"` on the private ADB server and stage `127.0.0.1` as the host. Use the S06 host-key rejection check before staging the correct key.

Set `ROOT` to `root`, `CORE` to `core`, `HC_SOCKET` to `coreSocket`, and `TERMINAL` to `structuredTerminal`. Open a second, interactive Core client in another terminal with the same private socket:

```sh
export HC_SOCKET
"$CORE" attach "$TERMINAL"
```

Leave that client attached throughout. Its terminal is interactive, not `--observe`. Do not type into it while Kelpi is sending. The fixture starts Pi with the bridge already installed and starts a separate unconfigured terminal for fallback.

## Walkthrough

1. Open Kelpi and select the structured terminal. Send a distinctive first prompt. The model writes `$ROOT/fragment-1` after emitting `synthetic `, then waits. Confirm that the first fragment appears in chat before releasing it with `touch "$ROOT/release-1"`. Confirm the rest of `synthetic loopback response 1` streams and the send settles.
2. Send a different second prompt. Wait for `$ROOT/fragment-2`, confirm the first fragment in chat, then `touch "$ROOT/release-2"`. Confirm the second full response. Switch to the terminal and back. Open the fallback terminal and confirm terminal access without a chat composer. Keep dialogs and custom Pi interfaces in the terminal.
3. Return to the structured terminal. Arm exactly one lost acknowledgement with `touch "$ROOT/drop-next-ack"`. Send a third distinctive prompt. The fixture forwards the request, drops its `accepted` record once, removes the marker, and writes `$ROOT/dropped-acks`. Confirm Kelpi reports an uncertain outcome. Wait for `$ROOT/fragment-3`, then `touch "$ROOT/release-3"`. Reconnect explicitly and confirm the original response is recovered, without submitting the prompt again. If the drop marker remains, the interruption did not occur; do not claim this check passed.
4. Capture the request log before and after reconnect. `$ROOT/bridge-requests` contains one JSON request per SSH Pi command. Verify that the third `prompt-v4` occurs once and that recovery uses only `status` for its original binding. `$ROOT/model-calls` records each model request and provides independent evidence of input count. Extra receipt fields are not compared by this fixture. Record the identity and response evidence without copying credentials.
5. Before selecting **Disconnect**, run `ss -Htn state established "( sport = :$PORT )"` on the fixture host and confirm it reports Kelpi's connection. After selecting **Disconnect**, confirm the same command reports no established TCP connections. Confirm every open command in `$ROOT/connections` has a matching close. This file records forced commands, not TCP connections. In the still-attached second Core client, type a fourth distinctive prompt and press Enter. Wait for `$ROOT/fragment-4`, run `touch "$ROOT/release-4"`, and observe the response in that client. Check `HC_SOCKET="$HC_SOCKET" "$CORE" get "$TERMINAL"` and the Pi session file under `$ROOT/session.jsonl`; compare the Core address, PID, `/proc/PID/stat` start ticks, and session ID with the initial values. Confirm the fourth prompt and response are in that original session. A response from a restarted Pi or a new Core terminal does not pass.

To check fresh attachment, force-stop and reopen Kelpi after the peer response, then send a new prompt to the same terminal. Release the next fragment and confirm the reply. While Kelpi is still attached, send a prompt from the second client and release its response. Attempt another Send in Kelpi. It should report that the session changed and retain the draft. Verify the rejected action did not call the model. Select **Send** again to submit the preserved draft against the refreshed session.

The fragment and release files are numbered by model call, not by UI action. If a prompt is retried or a model call fails, the numbers can differ. Inspect `model-calls` and start a fresh fixture rather than assuming a match. The synthetic model adds the call number to each response. Use distinct input text to match requests and responses in the evidence. It does not test a real model provider. The dropped acknowledgement is a fixture-controlled SSH interruption, not a full network outage.

Record the APK revision, Android and host versions, prompts, host identity, observations, connection and request evidence, setup, cleanup, and any limits. Host logs can contain prompt text and bindings; treat them as private.

## Check draft clearing while chat is hidden

Use a fresh fixture and a stable `draftProfileId`. Enter a distinctive draft and verify that it returns after a force-stop and relaunch before sending it.

1. Drop the send acknowledgement and release the model response as in step 3. Confirm the outcome is unknown and the draft is still visible.
2. Run `touch "$ROOT/hold-status"`, then select **Reconnect**. Wait for `$ROOT/status-held`, then select **Open terminal**. Confirm the terminal pane is visible before you run `touch "$ROOT/release-status"`. The fixture holds the reply for at most 24 seconds.
3. Wait for `$ROOT/status-sent`. Verify the request log still has one `prompt-v4` and the model log has one call. Leave the terminal open and allow time for the asynchronous draft clear. Force-stop and relaunch without returning to chat first. Select the original session and verify that the draft is gone.
4. Repeat with a fresh fixture. Before **Reconnect**, edit the draft and change it back to the exact sent text. After relaunch, verify that the draft remains. The edit creates a new revision even though the text matches.

## Cleanup

Uninstall the prototype as in S06. Detach the second client. Stop the fixture with `kill -TERM "$HOST_PID"; wait "$HOST_PID"`; it stops its own Core and SSH processes and removes its keys and temporary root. Remove `HOST_DIR`, the emulator port mapping if one was created, and the private emulator and ADB server. Do not stop unrelated host processes or services.
