# R01: terminal keyboard input on API 36

**Passed in two fresh leases on the same API 36 emulator image.** Both Android LatinIME taps and injected keyboard events reached the selected terminal. The sampled Pi turns and Core terminal history showed no matching submissions or shell output in the other terminal. These samples do not exclude transient, unsubmitted input. This checks foreground routing, not full R01 acceptance.

Used evidence checkout `056dbb0` and the unchanged [foreground APK from 5cb4094](../foreground-5cb4094.md). The copied renderer-enabled ordinary debug APK matched SHA-256 `8a3b9c3f233c54575b0cbc86378dcfcb47479fd4474a3f6ca158d0bcb98325cf` before install. No rebuild, prototype launcher or test activity.

## What reached Core

| Selected target | On-screen LatinIME, including Return | Injected keyboard events, including Enter |
| --- | --- | --- |
| Pi `t2` | [Typed kelpiethzdls](pi-entry.png) and received [W01 reply kelpiethzdls](pi-ime.png). | Received [W01 reply kelpivczvrwz](pi-keys.png). |
| Shell `t1` | [echo wyukcrq](shell-ime.png) printed `wyukcrq` on its own line. | [echo coigdrj](shell-keys.png) printed `coigdrj` on its own line. |

The [sanitized log and assertion results](observations.txt) include independent guest observations before input, after each Pi and shell submission, and after disconnect. Screenshots are cropped to the terminal and keyboard area.

- The initial chat control produced one Pi custom prompt. Before tapping Return, a second Core client saw the first terminal token in Pi's editor, but the model still had only one request. After each submission, Pi recorded an ordinary user message and a matching assistant reply. The loopback model received three requests total, counting the latest user message per request rather than repeated history.
- The shell history contained only its prompt during both Pi submissions. Each shell command then produced a separate output line and a fresh prompt. Neither shell marker appeared in Pi's Core history. Pi's transcript remained byte-for-byte unchanged from the second terminal reply through disconnect.
- Core reported the same live Pi (`t2`, PID 903, start ticks 1479) and the session header digest stayed constant. After disconnect, both processes were still live. The checks used separate guest SSH commands (`hc get`, `hc ls`, `hc read --lines 100`), not a continuously attached observer. No guest client sent terminal input.

## Rerun the probe

Set up the pinned inputs from the [W01 replay instructions](../../w01/stale-send/README.md) on an unprivileged Linux host. Use the same API 36 image and set `ANDROID_HOME` to its SDK root. From the repository root, run:

```sh
python3 docs/evidence/r01/keyboard-api36/replay.py /absolute/path/to/app-debug.apk
```

The probe checks the APK digest and reuses the W01 private Android and guest lease. It accepts no device, SSH host, or key argument. It expects the LatinIME layout at 1080 × 1920 and density 280; the terminal, transcript and model assertions must pass for a successful result. The [rerun log](rerun-result.txt) records a fresh lease with six passing checkpoints and successful teardown. The screenshots and `observations.txt` are from the initial run.

## Initial run conditions

1. Used the [W01 disposable guest and emulator](../../w01/stale-send/README.md) with the foreground run's direct SSH setup. The private ADB server listed only the fresh Android 16 x86_64 AVD (build `BE2A.250530.026.D1`, 1080 × 1920, density 280). Reversed port 22222 to the standalone guest. Used Core 0.1.23, Herdr App 0.1.21, Pi 1.10.0 and the checkout's bridge. In the scratch model only, replaced the stale-send token pattern with `(?:w01control\d+|kelpi[a-z]+)(?: directmarker)?` to accept lowercase terminal prompts.
2. Cold-started `jp.ydog.kelpi/.MainActivity`, verified the guest fingerprint and authorized the app-generated key without a forced command. Selected **W01-Alpha** → **t2**, sent the chat control and waited for its matching answer. Used **Open terminal** on that selection.
3. Tapped **Keyboard**. With `show_ime_with_hard_keyboard=0`, Android reported `mInputShown=true` but no keys were visible, even after tapping the pane. Set `settings put secure show_ime_with_hard_keyboard 1` on the disposable AVD. The visible keyboard was `com.android.inputmethod.latin/.LatinIME`, serving ConnectBot's `ImeInputView`. Used only `input tap` on visible keys for each IME turn. Toggled **Keyboard** off and confirmed `mInputShown=false` before using `input keyboard keyevent` with individual letter, space (shell only) and Enter key codes.
4. Used **Back to chat** → **t1**. The Pi extension warning and **Open terminal** appeared without a composer. Opened the shell and repeated both input methods. Returned to chat, disconnected and checked both terminals again.

Uninstalled Kelpi, stopped the fixture, removed the reverse mapping and shut down the AVD, VM and ADB server. The lease exited 0 with no remaining namespace processes or TCP listeners and removed its scratch directory.

The injected events simulate hardware-style keys, not a physical keyboard. The tap checks cover visible LatinIME keys, not a specific input-connection callback, composing text, other IMEs or other devices. The Pi screenshots show the replies but not legible prompt text in the submitted user rows. The transcript, not those rows, establishes the submitted text. To investigate rendering separately, compare the same submitted turn in Kelpi and a reference terminal, then check whether the text is missing or obscured by foreground and background colors. This observation does not cover Japanese text composition.
