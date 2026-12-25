# Lose the first accepted acknowledgment of a live Pi prompt

**Pass for one API 36 run.** Kelpi showed **Send outcome unknown**, not **Session changed. Your message was not sent.** One explicit **Reconnect** recovered the exact stopped answer without a second Send. Kelpi also showed **Response completeness is unknown.**

[Sanitized lease log](lost-pi-ack.txt) · [API 26 run and manual rerun](lost-pi-ack-api26.md) · [Earlier mid-stream interruption](interrupted-pi-turn.md)

## What was cut

At `3ff320b`, the [W01 private emulator and disposable VM](../w01/stale-send/README.md) used the [#123 relay and connection recorder](automatic-ssh-reconnect.md), Core 0.1.23 and Pi 1.10.0. The lease verified the unchanged [renderer-enabled ordinary debug APK from 5cb4094](foreground-5cb4094.md) before installation: SHA-256 `8a3b9c3f233c54575b0cbc86378dcfcb47479fd4474a3f6ca158d0bcb98325cf`.

The guest fixture copied the [Pi bridge](../../../host/pi/kelpi-bridge.ts) inside the VM before starting Pi. It left acceptance, identity checks, status handling and SSH authentication intact. The driver armed the guest with the exact fresh marker and held the loopback model before its reply.

The bridge's context handler verifies the owned prompt on the session branch and in model context before calling `send` with `kind: "accepted"`. The executed guest hook below went in `send` after `if (socket.destroyed) return;` and before either `socket.end(line)` or `socket.write(line)`. `dropped` started as `false` in the fresh Pi process. `audit` appended JSON lines to a guest file, not to the subscriber socket.

```ts
const frame = JSON.parse(line);
if (frame.kind === "accepted" && run?.phase === "accepted") {
  const marker = readFileSync("/home/w01/.w01-stale-send/marker","utf8").trim();
  if (!dropped && marker === run.prompt && /^w01control[0-9]+$/.test(marker)) {
    dropped = true;
    audit({event:"drop",kind:frame.kind,marker,pid:process.pid,session:run.acceptedIdentity.sessionId,entry:run.entryId,bytes:socket.bytesWritten});
    socket.once("close",()=>audit({event:"closed",bytes:socket.bytesWritten}));
    socket.destroy();
    return;
  }
  audit({event:"other-accepted"});
}
```

The audit showed **zero bytes written on this subscriber socket** both at interception and at close, and no `other-accepted` event. The hook returned without handing the matched frame to the writer. Unlike the earlier test, it closed the Pi subscriber rather than deliberately cutting the SSH transport.

## What the log shows

The guest printed its cumulative audit at three checkpoints. The repeated `drop` and `closed` lines are the same events. The final audit contains one drop, one close, one status request and one settled reply. UI lines list selected labels from Kelpi accessibility snapshots.

- **Held:** The model logged one request with one marker occurrence. Pi recorded one structured prompt and no assistant entry. Android showed **Connected**, **t2 (selected)** and the unknown outcome.
- **Stopped:** After release, Pi recorded one stopped answer. Android still showed the unknown outcome. Tapping **Reconnect** once produced **Checking response…**, then **Response finished** with `W01 reply w01control1798168231083885456`.
- **Final:** Six seconds after observing recovery, the counts remained one request, one prompt and one assistant entry. All samples matched live `t2`, Pi PID 901, start ticks 918, the original session header and prompt entry `96f311e4`. The driver also used `cmp original connection` at each sample and tested the final Android `pidof` against the initial PID before cleanup. The sanitized log retains the successful lease exit, not the underlying connection record or final PID command output.

Uninstall and fixture shutdown succeeded. The lease exited 0 with no remaining namespace processes or TCP listeners and removed its scratch directory. This run does not establish automatic turn recovery, behavior after process replacement, general response completeness or full R01 acceptance.
