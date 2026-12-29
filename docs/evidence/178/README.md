# Verify the terminal shortcut row (#178)

Use a fresh emulator or test device, the ordinary renderer-enabled debug APK, and a disposable Core host per the [isolation guide](../test-isolation.md). Use an IME that supports visible preedit, such as a Japanese keyboard with an unconfirmed conversion.

On the test host, start a Core terminal that displays each input byte in hex. Raw mode prevents the shell line discipline from handling Ctrl+C or Ctrl+D before the byte is observed. With GNU `od`:

```sh
hc run --bg --name shortcut-probe -- sh -c 'stty raw -echo; printf "Ready\r\n"; exec od -An -v -w1 -tx1'
```

Watch the same Core terminal from a second client so you can check the input even while the editor is open. `Ready` should appear with no hex bytes below it.

1. From Kelpi, open `shortcut-probe`. Check the fresh row shows **Esc**, **Tab**, **Ctrl+C**, and **Ctrl+D** in that order. Tap each once in order and check for exactly `1b`, `09`, `03`, `04`, with no other bytes.
2. Open **Edit keys**, move Tab earlier, hide Ctrl+C, and tap **Done**. Confirm the row shows Tab, Esc, Ctrl+D and the byte transcript did not change. Force-stop and relaunch Kelpi, reconnect to the saved test host, and reopen `shortcut-probe`. Check the edited row persists without sending input. Tap the first key once and confirm exactly one more `09`.
3. Open the terminal keyboard and start composing text without confirming it. Check that no text reaches the probe. Open **Edit keys**, tap **Reset to defaults**, and tap **Done**. Check the default row returns and the byte transcript is unchanged. With the preedit still pending, tap **Tab** once. Check for exactly `09` with no text bytes. Then explicitly confirm the preedit using the IME and check that its UTF-8 bytes appear exactly once. This last step confirms the pending text was not silently discarded.
4. Reopen Kelpi and check the reset persisted. End the disposable probe terminal from the host and tear down the isolated test environment.

Record the APK SHA-256, source commit, Android and IME versions, byte transcript, and cleanup result. This procedure is not itself evidence of a pass.
