# Fixture-only Pi image input

This contract exercises the existing StreamLocal bridge in a disposable Pi 1.10.0 process. It does not add an Android picker or enable image sending on an installed bridge. [#176](https://github.com/yDog-1/kelpi/issues/176) owns that work. The [typed-input probe](../176/README.md) established that Pi can submit an image without simulating terminal input.

## Wire contract

Use the existing compact JSON Lines framing and the version `4` envelope. The installed bridge still advertises the same operations and handles `prompt-v4` as before. Only the test extension registers the image fixture. The fixture advertises `capabilities["image-prompt-v1"]` when it has a terminal ID, owns the foreground process group, is idle without pending input, and has selected an image-capable mock model on `127.0.0.1`.

1. Discover the selected session with `identity`. Open another connection to **that** verified endpoint. Send `image-prepare-v1` with `terminal`, `expected` (PID, start ticks, session, and branch leaf), and `attachPermit` from discovery. No image or caption is sent during preparation.
2. Keep the connection open. `image-prepared` returns a `confirmation` valid only on that connection and for at most 30 seconds. Cancel with `image-cancel-v1` or close the connection without sending the payload. Neither submits a turn.
3. Only on explicit confirmation, send `image-prompt-v1` with `confirmation`, unique UUID v4 `requestId` and `token`, `png` (the exact synthetic base64 PNG), and an optional UTF-8 `caption` of at most 1,024 bytes. The 64 KiB frame cap remains in force. The bridge checks the current target, foreground ownership, model, attachment, and duplicate binding again. The confirmation is consumed by this attempt. A client cannot reconnect and reuse it.
4. `accepted` includes `userEntryId` and means Pi committed the exact typed user message to the selected branch. `settled` includes `image.userEntryId` and `image.assistantEntryId`, and means that the attributed response completed. Both records carry the original `requestId` and `token`. A lost or incomplete response is **unconfirmed**. A client may query `status` read-only for that pair on the original target; it must not resubmit, fall back to text, or use a different target. A disconnect or foreground change after submission does not prove nothing was sent. Pi can already have recorded the input on the original branch even if the bridge aborts the model request.

The fixture allows only its known synthetic PNG, not arbitrary user data. It disables tools, automatic retries, and automatic compaction. The bridge aborts a repeat model attempt for a turn it still owns. A new, explicitly submitted Pi turn can include the earlier image in its conversation history. This check covers the Pi-side contract over the existing private socket; it does not change or exercise Android's saved-host/Space authorization or production image validation.

## Run the fixture

From the repository root on Linux, use Node.js 22.18 or later, Python 3, and Pi 1.10.0 on `PATH`:

```sh
node --test host/pi/kelpi-image-bridge.test.mjs host/pi/kelpi-bridge.test.mjs
python3 -B host/pi/test_tty_supervisor.py
```

The image test uses disposable Pi processes, temporary account and settings paths, and an HTTP model bound to loopback. No SSH host, real provider, user image, or credentials are required.
