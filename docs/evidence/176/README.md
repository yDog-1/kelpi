# Terminal composer image input: Pi 1.10.0 probe

[#176](https://github.com/yDog-1/kelpi/issues/176) follows the terminal text composer verified in [#241](https://github.com/yDog-1/kelpi/pull/241). This probe checks Pi's input interface against Kelpi main at `8faf1d9`. It does not add image handling to Kelpi. See the [Android fixture replay](android-composer.md) for the follow-up.

## Verified on a disposable local Pi

Pi 1.10.0 documents [`pi.sendUserMessage(content, options?)`](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/extensions.md#pisendusermessagecontent-options) with typed text and image parts. On an idle Pi it starts a turn directly; that is a submit operation, not a way to prefill the editor. The documented `setEditorText` and `pasteToEditor` methods accept text. Pi's clipboard shortcut reads the clipboard where Pi runs, not the Android picker result. The documented [RPC prompt](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/rpc-commands.md#prompt) also accepts images, but [RPC starts a subprocess](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/rpc.md#start-rpc-mode); it is not a way to target the already-running interactive Pi.

On Linux, run:

```sh
python3 docs/evidence/176/probe.py /absolute/path/to/pi-1.10.0/bin/pi
```

The probe starts an interactive Pi in a fresh PTY with a temporary home, no saved session, and a model that advertises image input on loopback. It loads [a disposable extension](image-input.ts), not the Kelpi bridge. Before the explicit fixture shortcut, the model receives zero requests. One `Alt+i` in the fixture sends only those shortcut bytes to the PTY (no Return) and produces one model request containing exactly one copy of the synthetic PNG and its caption. No real SSH host, photos, or model provider are used.

## Missing interface on Kelpi main

- [Terminal paste](../../../app/src/terminal/java/jp/ydog/kelpi/terminal/TerminalPaste.kt) sends text bytes, bracketed when supported. Bracketed paste does not define an image part or a remote file upload. Pasting a `content://` URI, a local path, or base64 text is not image delivery.
- The [Android Pi client](../../../app/src/main/kotlin/jp/ydog/kelpi/pi/PiSessionClient.kt) sends `text` in `prompt-v4`. The [current extension](../../../host/pi/kelpi-bridge.ts) advertises no image operation or active-model image support. It admits a nonempty `text` and sends that string as a custom message. Adding an `images` field to `prompt-v4` would be ignored; it could send the caption alone and appear to succeed. Run ownership and receipts currently correlate that custom message by type, string content, and token. They do not cover a typed user message sent through `pi.sendUserMessage`.

## Bounded prerequisite before the Android picker

Prove a separately versioned, opt-in image send on the **existing** bridge in a disposable fixture. It should advertise support only when the selected live Pi and its active model can accept images, and recheck at admission. Use a bounded, validated single image and optional caption. Bind the request to the original host, live foreground process, terminal, session, and branch. Prove that an acknowledged send belongs to that request, and that an unconfirmed send is not replayed. Include an unsupported bridge/model and a stale or replaced target as zero-delivery controls. Do not fall back to a text send, a shell command, or a separate Pi process.

Only after that contract is verified should the Android composer add a system picker for a single image, keep the selection and caption cancellable and bound to the original target, and invoke the image operation only on explicit **Send**. Android picker cancellation, disconnect, pane switches, and one-send delivery through the composer are not verified here. No new host service, automatic installation, broad media permission, or sync is proposed.
