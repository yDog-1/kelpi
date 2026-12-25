# Verify Japanese input in Terminal

Use an isolated Core host with two disposable terminals and a physical Android device with a Japanese IME. Follow the [test isolation guide](test-isolation.md). Use a raw PTY byte recorder, not a shell, as the foreground program in each terminal. Configure the recorder to make no terminal queries so its capture contains only keyboard input.

1. Open the first terminal and tap **Keyboard**. Compose `にほんご`, cycle through candidates, and cancel. Check that the capture is empty. Repeat and commit `日本語`. Check that the capture contains `e6 97 a5 e6 9c ac e8 aa 9e` once with no CR or LF.
2. Press Enter separately and check for the terminal's normal Enter bytes. Check Backspace, Ctrl+C, and Esc with no preedit. Check that Backspace during preedit changes only the local text.
3. Start a new composition. Switch terminals and check that neither capture contains the unfinished text. Repeat with a connection loss during composition. Reconnect and check that Kelpi does not replay the text.
4. Have the recorder enable bracketed paste by writing `ESC [ ? 2 0 0 4 h` to its PTY. Tap **Paste text**, enter two lines, and tap **Cancel**. Check that no bytes were added. Open the editor again, enter `一行目` and `二行目` on separate lines, and tap **Paste**. Check for `ESC[200~`, the UTF-8 text with one LF between the lines, and `ESC[201~`. Verify that no Enter follows the closing marker.
5. Disable bracketed paste with `ESC [ ? 2 0 0 4 l` and try the same multiline paste. Check that the capture did not change and that the editor still contains the draft. Drop the connection while the editor is open. Check that the draft is still visible and cannot be sent to a replacement attachment.

Bracketed paste relies on the foreground program enabling and honoring the terminal protocol. Switch programs only between checks so the capture has one known recipient.

Record the APK version and SHA-256, Android version, IME name and version, host setup, and observed results. Record candidate confirmation, cancellation, pane switching, and disconnect separately. If setup blocks a step, record it as not run.

## Direct input limitation

Kelpi sends a candidate when the IME calls `commitText`, or when Enter confirms an active preedit in Kelpi's editor. That Enter sends the candidate, not a terminal Enter. Kelpi does not send text on `finishComposingText` alone. Android can call it when focus is lost, so it is not proof of candidate confirmation. An IME that confirms a candidate only with `finishComposingText` loses that candidate in direct input. Use **Paste text** with such an IME.

## Physical-device result

Not run. ADB listed the USB device as `no permissions`. The JVM fake-sink tests do not establish which `InputConnection` callbacks a real Japanese IME uses.
