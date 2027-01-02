# Verify direct Japanese input in Terminal

Use the ordinary debug APK, a Japanese IME, and [isolated test resources](test-isolation.md). Run [the raw PTY recorder](terminal-paste-capture.py) as the foreground program in two disposable Core terminals. Leave bracketed paste off for this check. For the **Paste text** editor, use the [separate paste procedure](terminal-paste.md).

From the checkout on the test host, run:

```bash
capture_a=$(mktemp -d)
capture_b=$(mktemp -d)
hc run --bg --no-parent --name ime-a -- python3 "$PWD/docs/evidence/terminal-paste-capture.py" "$capture_a"
hc run --bg --no-parent --name ime-b -- python3 "$PWD/docs/evidence/terminal-paste-capture.py" "$capture_b"
```

Send input only from the Kelpi instance under test. Use `wc -c` on both `input.bin` files before and after each action. Inspect new bytes with `od -An -v -tx1`.

1. Open `ime-a` in Kelpi and tap **Keyboard**. Compose `にほんご`, cycle through candidates, and cancel. Verify that neither PTY received bytes.
2. Repeat and select `日本語`. Verify that `ime-a` received exactly `e6 97 a5 e6 9c ac e8 aa 9e` and `ime-b` received nothing. No CR or LF should follow the text. Press Enter separately and check for the terminal's normal Enter bytes.
3. Check Backspace, Ctrl+C, and Esc with no preedit. Check that Backspace during preedit changes only the local text. Check that Ctrl+Enter and Alt+Enter do not send the candidate.
4. Start another composition. Hide the keyboard with Android Back and check both PTYs for zero bytes. Repeat with Kelpi's **Keyboard** toggle, loss of window focus, a switch to `ime-b`, and an interruption of the SSH connection. Reopen the keyboard or reconnect after each action and check that Kelpi did not send or replay the unfinished text.

Record the exact APK commit and SHA-256, Android build, IME name and version, host setup, and byte deltas. Record setup failures as not run. Stop the recorders with `hc kill ime-a` and `hc kill ime-b`, then delete the captures.

To identify the Android callback path, repeat the direct-input checks with non-suspending logpoints in `TerminalImeInputView`. Log callback names and order, not text or buffer contents. Include `commitText`, `finishComposingText`, the Enter branch in `handlePreeditKey`, and `retire`. Use the run without the debugger for the PTY result.

## Check a zero-length deletion

If a test IME can issue explicit `InputConnection` calls, send `deleteSurroundingText(0, 0)` once with visible preedit and once with no preedit. Check that the call reports success and changes neither the screen nor the PTY. Then press Backspace once with no preedit. Check for one normal terminal Backspace, not an extra byte from either zero-length request. Repeat with `deleteSurroundingTextInCodePoints(0, 0)` if the test IME supports it. Record this separately from the target Japanese IME check.

## Direct input limitation

Kelpi sends a candidate when the IME calls `commitText` or when Enter confirms an active preedit in Kelpi's editor. That Enter sends the candidate without sending a terminal Enter. Android's [`finishComposingText`](https://developer.android.com/reference/android/view/inputmethod/InputConnection#finishComposingText()) does not carry a reason or text. Kelpi does not send on that callback alone because the same callback can end an unfinished composition. An IME that uses only this callback to confirm a candidate is not supported for direct input. Use **Paste text** with that IME.

Track physical-device results in [#189](https://github.com/yDog-1/kelpi/issues/189). A JVM fake sink cannot establish which callbacks a real IME uses. The [Sumire replay on `91927c2`](https://github.com/yDog-1/kelpi/pull/155#discussion_r5059017703) is historical evidence for the `commitText` path, not a result for the current build or the target physical device.
