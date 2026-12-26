# Terminal paste acceptance procedure

Not yet run. Use the ordinary debug APK built with the pinned production renderer and a disposable host and terminal. Record the APK SHA-256, Android and host versions, setup, and results. This procedure does not test direct IME input.

On the host, start the raw PTY recorder from the repository:

```bash
capture=$(mktemp -d)
hc run --bg --no-parent --name paste-test -- python3 "$PWD/docs/evidence/terminal-paste-capture.py" "$capture"
```

Open `paste-test` in Kelpi. Only the Kelpi instance under test should send input. Inspect `"$capture/input.bin"` with `od -An -v -tx1` and record its byte count before each action.

1. Run `touch "$capture/bracketed-paste"` on the host and wait for **Bracketed paste: on** in the terminal. Open **Paste text**, enter two lines, and cancel. Verify that no bytes were added.
2. Open **Paste text** again. Enter `一行目` and `二行目` on separate lines and tap **Paste**. Verify exactly `ESC[200~`, the UTF-8 text with one LF, and `ESC[201~`, with no trailing Enter.
3. Run `rm "$capture/bracketed-paste"` and wait for **Bracketed paste: off**. Try the same multiline paste. Verify that no bytes were added and the draft remains visible.
4. Disconnect while the editor is open. Verify that the draft remains visible and cannot be sent to a replacement attachment. Check ordinary Keyboard and Enter behavior separately.

Stop the recorder with `hc kill paste-test` and delete the capture. Record setup failures as not run, not as a pass. The host-only tests do not establish Android behavior.

The terminal paste composer keeps its draft and original pane target in the launcher ViewModel across activity recreation. A recreated pane is not substituted for that target; a detached target cannot send. Paste drafts are memory-only and do not survive process death. An in-flight write is never retried automatically, and the original pane rejects another paste until that write finishes.
