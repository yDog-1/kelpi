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

Record the APK SHA-256, source commit, Android and IME versions, byte transcript, and cleanup result.

## API 36 acceptance result

**Passed** on the locally built ordinary, renderer-enabled debug APK from `fd7806ddc43454b407b705fde0b60de744f63fe0` (the product code is unchanged by this evidence update).

- APK SHA-256: `edeba55d1a0a4a0ef9f5d6004622c7f7da84f6d56ab6ca650c6bdeca80f6abf5`. The ordinary APK packaging check also passed.
- Android 16 / API 36 build `BE2A.250530.026.F3`, emulator `37.3.9.0`, disposable Core `0.1.23`, published herdr-kt `0.4.0`. The emulator, private ADB server, and SSH guest ran in a loopback-only test lease. The app connected using a test key generated in its normal setup UI.
- The test selected one raw PTY (`t1`). A guest-side reader recorded the exact bytes received on that PTY. The layout was read from the visible buttons in the app; both relaunches were confirmed cold.
- For preedit, a separately installed test IME called `setComposingText("かな", 1)` on Kelpi’s terminal input connection and reported pending only on success. It cleared its pending flag on input restart or finish. Its explicit commit button called `commitText("かな", 1)` only while that preedit was still pending. The test did not modify the renderer or the app’s IME implementation.

| Observation | Visible shortcut order (when checked) | Bytes added to the PTY |
| --- | --- | --- |
| Fresh terminal | Esc, Tab, Ctrl+C, Ctrl+D | None |
| Four explicit taps, sampled after each tap | — | `1b`, then `09`, then `03`, then `04` (one byte per tap) |
| Move Tab earlier, hide Ctrl+C, and close the editor | Tab, Esc, Ctrl+D | None |
| Force-stop, cold-launch, reconnect, and reopen the same terminal | Tab, Esc, Ctrl+D | None |
| Tap the first key after restart | — | `09` |
| Reset and close the editor | Esc, Tab, Ctrl+C, Ctrl+D | None |
| Stage IME preedit `かな` | — | None |
| Reorder, hide, and reset again while preedit is pending, then close the editor | Esc, Tab, Ctrl+C, Ctrl+D | None |
| Tap Tab while preedit is pending | — | `09` only |
| Explicitly commit from the test IME | — | `e3 81 8b e3 81 aa` exactly once |
| Cold-launch again and reopen the terminal | Esc, Tab, Ctrl+C, Ctrl+D | None |

The replay exited zero. Namespace cleanup found no remaining processes or TCP listeners; scratch cleanup removed the leased runtime and credentials. No physical device or production host was used.

On tested candidate `fd7806d`, [debug APK and JVM tests](https://github.com/yDog-1/kelpi/actions/runs/52444409417), the [monitoring fixture](https://github.com/yDog-1/kelpi/actions/runs/52444409383), and [Actions lockfile verification](https://github.com/yDog-1/kelpi/actions/runs/52444409364) completed successfully.
