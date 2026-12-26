# Terminal paste acceptance procedure

Use the ordinary debug APK built with the pinned production renderer and a disposable host and terminal. Record the APK SHA-256, Android and host versions, setup, and results. This procedure does not test direct IME input.

On the host, start the raw PTY recorder from the repository:

```bash
capture=$(mktemp -d)
hc run --bg --no-parent --name paste-test -- python3 "$PWD/docs/evidence/terminal-paste-capture.py" "$capture"
```

Open `paste-test` in Kelpi. Only the Kelpi instance under test should send input. Inspect `"$capture/input.bin"` with `od -An -v -tx1` and record its byte count before each action.

1. Run `touch "$capture/bracketed-paste"` on the host and wait for **Bracketed paste: on** in the terminal. Open **Paste text**, enter two lines, and cancel. Verify that no bytes were added.
2. Open **Paste text** again. Enter `一行目` and `二行目` on separate lines and tap **Paste**. Verify exactly `ESC[200~`, the UTF-8 text with one LF, and `ESC[201~`, with no trailing Enter.
3. Run `rm "$capture/bracketed-paste"` and wait for **Bracketed paste: off**. Try the same multiline paste. Verify that no bytes were added and the draft remains visible.
4. With the editor open, end only the test SSH session on the disposable host. Wait for reconnection. Verify that the draft remains visible, **Paste** is disabled, and the original PTY receives no extra bytes. Cancel the editor, open a second test terminal, and verify that its PTY received no automatic input. Check ordinary Keyboard and Enter behavior separately.

Stop the recorder with `hc kill paste-test` and delete the capture. Record setup failures as not run, not as a pass. The host-only tests do not establish Android behavior.

## Emulator results

The local ordinary debug APK (`e242b95a1367ffeebdb33c269cdda212fd50aee7c34e83051a28f5fa022f59fa`, SHA-256) passed the production renderer packaging check. The worktree snapshot observed during the replay was Git tree `b354aeafe415d01bdb1d07653bbad84dae964de5`, which matches commit `dcad6be09b76732b93518f3f39fe988f06312b4d`. This identifies the observed source tree, not CI build provenance.

The test used a fresh Android 16 Google APIs x86_64 emulator (API 36, `BE2A.250530.026.F3`), private ADB, and a disposable W01 host with Core 0.1.23 over loopback-only SSH. A test helper placed synthetic text on the emulator clipboard. Android's Paste menu filled Kelpi's editor; Kelpi's buttons controlled transmission.

| Action | Raw PTY result |
| --- | --- |
| Cancel with bracketed paste enabled | 0 bytes |
| Paste `一行目` and `二行目` separated by LF | One 31-byte frame: `1b 5b 32 30 30 7e e4 b8 80 e8 a1 8c e7 9b ae 0a e4 ba 8c e8 a1 8c e7 9b ae 1b 5b 32 30 31 7e`. No trailing CR or LF. |
| Try the same paste with bracketed paste disabled | Refused; both lines remained visible. 0 additional bytes. |
| Rotate to landscape and back after refusal | The draft and refusal remained visible. 0 additional bytes. |
| Press Return separately in the ordinary terminal keyboard | Exactly `0d` added. |
| Lose the SSH session with an open draft (step 4) | In a separate run of the same APK in a fresh isolated emulator, only Kelpi's test SSH session was terminated on the disposable host. Kelpi reconnected automatically. Both draft lines remained visible, the editor reported the terminal was unavailable, and **Paste** was disabled. The original and second PTYs each recorded 0 bytes before transport loss, after reconnect, and after cancelling the editor and opening the second terminal. |

These results cover the paste editor on an emulator, not direct IME input or physical devices.

## Draft lifetime

The terminal paste composer keeps its draft and original pane target in the launcher ViewModel across activity recreation. A recreated pane is not substituted for that target; a detached target cannot send. Paste drafts are memory-only and do not survive process death. An in-flight write is never retried automatically, and the original pane rejects another paste until that write finishes.
