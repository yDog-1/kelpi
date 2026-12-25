# R01: terminal keyboard input on Android 8.0 (API 26)

**Both input methods reached the selected terminal in one fresh x86_64 lease.** The [six guest samples](observations.txt) showed no crossed submissions or output. They cannot exclude transient or unsubmitted input between samples. This is not full R01 acceptance or a release check.

| Target | Visible Android LatinIME taps, including Return | Injected key events with IME hidden, including Enter |
| --- | --- | --- |
| Pi `t2` | [Editor before Return](pi-entry.png) → [W01 reply kelpiethzdls](pi-ime.png) | [W01 reply kelpivczvrwz](pi-keys.png) |
| [Fallback shell `t1`](fallback.png) | [echo wyukcrq](shell-ime.png) printed `wyukcrq` | [echo coigdrj](shell-keys.png) printed `coigdrj` |

Before the first Return, Core showed the token in Pi’s editor and the model had only the chat control. Each terminal submission added one matching model request and one ordinary user/assistant pair. The shell stayed at its prompt during both Pi turns. Both shell commands produced standalone output and a new prompt. Neither marker appeared in Pi’s sampled history. Pi’s transcript stayed byte-identical from the second terminal reply through disconnect. Both terminals retained their initial live process and foreground IDs; Pi’s start ticks and session header digest also matched.

**Rendering follow-up:** The submitted Pi user rows look blank, as on [API 36](../keyboard-api36/README.md). The editor text and replies are legible. Core history and Pi’s session establish the submitted text, not those rows. Compare the same turn in a reference terminal before attributing this to missing glyphs or color contrast.

Injected events do not test a physical keyboard. The tap result covers visible LatinIME keys on this image, not a particular input callback, text composition, other IMEs or physical devices.

## Manual rerun

Use evidence checkout `bdb9574`. Follow the [API 36 keyboard probe](../keyboard-api36/README.md) with the [API 26 foreground launcher changes](../foreground-api26.md). Use the same renderer-enabled ordinary debug APK from `5cb4094`, not a rebuild. Verify both digests in [observations.txt](observations.txt).

1. Export the [W01 inputs](../../w01/stale-send/README.md), except set `W01_IMAGE` to the trusted local `system-images;android-26;default;x86_64` revision 1 directory and `ANDROID_HOME` to its SDK root. In a scratch copy of [replay.py](../keyboard-api36/replay.py), point `HERE` to the absolute original `keyboard-api36` directory and load a scratch [driver.sh](../keyboard-api36/driver.sh) instead of the original. Keep the APK check, model adaptation, copied checker, namespace and device ownership checks, serial pin, direct reverse and cleanup traps. Use fresh keys, VM, AVD and ADB server. Do not attach to an existing device.
2. Before writing the generated script, change the lease target from `android-36` to `android-26` and the boot check from `$api == 36` to `$api == 26`. For interactive inspection, raise the inner timeout from 650 to 1800 seconds, retaining the 20-second kill grace. Replace the lease tail starting at `apk_size=` with:

   ```sh
   "${device[@]}" install app-debug.apk
   "${device[@]}" shell input keyevent 82
   "${device[@]}" shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n jp.ydog.kelpi/.MainActivity
   python3 ui.py start
   ```

3. Keep the driver's authorization, chat control, capture and identity functions. After opening Pi, tap **Keyboard**, wait two seconds, then set `show_ime_with_hard_keyboard` to 1 as in the driver. Skip the API 36 pane tap. Check both `ime true` and actual pixels with `"${device[@]}" exec-out screencap -p` before typing. At 1080 × 1920, density 280, use these half-size coordinates in `type_keys` (keep the original doubling and 48.6 horizontal step):

   ```python
   rows = [('qwertyuiop', 24, 730), ('asdfghjkl', 49, 793), ('zxcvbnm', 78, 858),
           (' ', 270, 922), ('\n', 501, 793)]
   ```

4. In the injected branch, replace `input keyboard keyevent` with `input keyevent` (keyboard is the default). Pass only the letters and space to this branch. After each batch, wait one second and use a separate `a input keyevent 66` for Enter. Keep Return in the tap branch. In an earlier lease the API 36 batch left the Pi token in the editor with only two model requests. Standalone `input keyboard keyevent KEYCODE_ENTER` reported invalid arguments. That lease did not pass.
5. Run `python3 /path/to/scratch/replay.py /absolute/path/to/app-debug.apk`. Use the driver's markers and checkpoint order. For the first Pi submission, require its editor token and one existing model request (the chat control) before tapping Return. Take the `ime` sample and require two requests before starting the injected-key submission. Wait four seconds after each Pi submission before sampling. Toggle **Keyboard** off and require `ime false` before each injected batch. Use **Back to chat** → **t1** and check the extension warning, absence of a composer and **Open terminal**. Repeat the two methods on the shell, allowing two seconds for each output. Do not send input from the guest.
6. Return to chat, tap **Disconnect**, require **Connect**, then capture the detached sample and identity. Run the unchanged [checker](../keyboard-api36/check.py) inside the lease with the chat control as its argument. Require all six samples and both identity comparisons. Save only sanitized output and cropped screenshots before cleanup. Uninstall Kelpi, stop the fixture and exit through the lease trap. Check the cleanup messages and exit status.
