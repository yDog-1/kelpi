# Recover an accepted Pi turn after SSH loss

One API 36 run passed with **automatic SSH reconnect followed by one explicit turn check**. Kelpi displayed the exact synthetic answer without another Send. It also displayed **Response completeness is unknown.**

See also the [API 26 run and host assertions](interrupted-pi-turn-api26.md).

## Replay conditions

At `e769e54`, reuse the [renderer-enabled ordinary debug APK from `5cb4094`](foreground-5cb4094.md). The app sources were unchanged. The lease verified SHA-256 `8a3b9c3f233c54575b0cbc86378dcfcb47479fd4474a3f6ca158d0bcb98325cf` before installing it. Use the [W01 private emulator and guest](../w01/stale-send/README.md) with the [#123 relay and connection recorder](automatic-ssh-reconnect.md). This run used Android build `BE2A.250530.026.D1`, Core 0.1.23 and Pi 1.10.0.

Use these changes in a scratch copy, not the stock `review` scenario:

1. Keep Kelpi visible. Send one fresh `w01control` marker to `t2`. Have the loopback model flush `W01 reply <marker>` as the first assistant SSE chunk. Wait on the guest `hold` file before emitting ` FINAL`, `stop` and `[DONE]`. Fail closed after 90 seconds.
2. Require **Connected**, **t2 (selected)**, **Receiving…** and the exact prefix in one Android snapshot. Verify one matching model request, one Pi `kelpi-s02-prompt` entry and no assistant entry. Save the session header and prompt record for comparison.
3. Block new relay forwarding and abort both ends of both live Android connections. Keep provisioning direct. Recheck the counts and gate before removing `hold`. Require a stopped assistant entry matching the marker in Pi before resuming forwarding. Leave Core and Pi running.
4. Require a new authenticated `hc connect` before touching the screen. If the selected turn shows **Response interrupted.**, tap its **Reconnect** once. Compare the finished text with the full expected string. Repeat the host checks six seconds later.

## Observations

The marker was `w01control1798166510074764928`. Before and immediately after the cut, the gate was closed and Pi had no assistant entry. Pi then recorded one stopped answer while forwarding was blocked. The host log prints the marker, not the full answer. The Android snapshot below records the exact recovered text.

Kelpi PID 1770 logged `CORE_SSH_STREAM_LOST`, then SSH attempt 2 became ready. The guest recorded a new source port, 50232 to 42544. The selected turn still showed the prefix and **Response interrupted.** After **Reconnect**, Android showed **Checking response…**, then **Response finished** with `W01 reply w01control1798166510074764928 FINAL`.

At all four samples, Core reported live `t2`, Pi PID 846, start ticks 918. The session header (`d7dcc0ff-6ebc-470d-ac57-2ef561f434a6`) and prompt entry (`de31d438`) matched the originals. The model recorded one request with one marker occurrence. Pi independently recorded one structured prompt. The final sample still had one assistant entry.

Two earlier leases stopped before confirming a cut. The second exposed two live relay connections where #123 expected one. Neither counted as a recovery test. The passing lease uninstalled Kelpi, stopped the fixture and exited 0. All three leases reported no remaining namespace processes or TCP listeners and removed their scratch directories.

This cut interrupted an acknowledged response, not an incomplete send or a lost acknowledgement. The run did not test unattended turn completion, general stream completeness, process replacement or full R01 acceptance.
