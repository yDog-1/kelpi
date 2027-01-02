# Replay Android image input in the isolated fixture

The fixture APK opens the same terminal composer used by the ordinary app. Only the fixture supplies an image destination. The ordinary terminal still pastes text only. This replay does not exercise the [optional installed bridge capability](../../../host/README.md#optional-image-input-bridge). Do not use personal photos, real hosts, or external providers for this replay.

The replay uses the Android system photo picker, two separate disposable image-capable Pi processes, a text-only Pi, and a Pi whose relay withholds the receipt. Each Pi uses a separate loopback model. The only accepted file is the [synthetic 1×1 PNG](probe.py) used by the [bridge contract](../244/README.md).

## Run the replay

Use NixOS x86-64 with KVM and bubblewrap. The launcher uses the Nix store for the programs it runs. It requires Node.js 22.18 or later, Pi 1.10.0, Python 3, and a licensed Android SDK with the API 36 Google APIs x86-64 system image. Review the [Android SDK terms](https://developer.android.com/studio/terms). Set `ANDROID_HOME` to the SDK and put the pinned `pi` on `PATH`. If `bwrap` is not on `PATH`, set `BWRAP` to its executable.

```sh
./gradlew -PkelpiFixture=true :app:assembleFixture
./docs/evidence/176/isolated-android.sh python3 -B docs/evidence/176/android-image-replay.py
```

The launcher creates a new API 36 emulator and a private ADB server. It refuses to run the replay if it finds another ADB transport or an installed Kelpi package. The replay imports one image into the disposable emulator, starts the local Pi processes, and checks image payload and model request counts for every target. It also checks the fixture text sink. Exiting the launcher discards the emulator and terminates the Pi processes.

## What the replay checks

1. Cancel the picker, select and remove the PNG, change the target and switch back, then disconnect and reconnect with an attachment. No image payload reaches any Pi. A text-only Pi still offers **Paste** and does not offer **Choose image**.
2. Select the PNG on target B. Edit the optional caption, then tap **Send image**. Only B receives the exact PNG and caption, once. The terminal text sink does not change.
3. Send to **Lost reply**. The original Pi receives one PNG, but the composer reports that delivery could not be confirmed. Closing and reopening after reconnect sends nothing further.

The JVM composer tests separately cover picker and file-read results that arrive after invalidation, and invalidation while a send is waiting to claim admission. A switch before the write claim revokes the attempt. After the claim, the write can already be in flight to the original pinned Pi; disconnect does not imply zero delivery.

## Check runner cleanup without Android

With Pi 1.10.0 on `PATH`, run the bridge and runner tests from the repository root:

```sh
node --test host/pi/image-fixture-*.test.mjs host/pi/kelpi-image-bridge.test.mjs host/pi/kelpi-bridge.test.mjs
python3 -B host/pi/test_tty_supervisor.py
```

The tests check that the runner closes its listeners and reaps its Pi processes on startup failure, timeout, and signals before or after readiness. An injected cleanup failure must return a nonzero exit status.

## Check the ordinary APK separately

Build `:app:assembleDebug` without `kelpiFixture`. Run the [ordinary APK check](../r01/APK-CHECK.md) against `app/build/outputs/apk/debug/app-debug.apk`. It rejects the fixture activity and transport classes. Use the [terminal paste procedure](../terminal-paste.md) for a separate ordinary-APK check against a disposable raw PTY. The fixture's text sink does not exercise that PTY path.

## Observed results

On `1d5ed09463a7298d8c162da03827e8fc75dd5233`, the Android 16 replay exited `0` on API 36 build `BE2A.250530.026.F3`. The fixture debug APK SHA-256 was `8b0ccf9ff448e4b1f471a410ce1011ab4f0c4d1634c8cec459219a6a2e34abfa`. Target B's loopback model received the exact synthetic PNG and the caption `SyntheticCaption176`. The lost-receipt target received the PNG once with no caption. The totals include a second tap after the uncertainty message and reopening the composer after reconnect.

| Target | Image payload frames | Model requests |
| --- | ---: | ---: |
| A | 0 | 0 |
| B | 1 | 1 |
| Unsupported | 0 | 0 |
| Lost reply | 1 | 1 |

The fixture runner and bridge suite passed 18 Node tests with Pi 1.10.0. The TTY supervisor regression also passed.

The ordinary debug APK SHA-256 was `63a980944399dd0b6d66c8e5325fcbe267493e32e4d1fba718f22de530d3a09c`. The same bytes built from `5bb4664` and `1d5ed09`. Android could not resolve the fixture activity in the ordinary package, and the APK check found neither fixture class. A separate API 36 replay over a disposable loopback-only W01 guest captured zero bytes on edit and cancel. **Paste** delivered this one 43-byte bracketed frame, with no trailing Enter:

```text
1b5b3230307e50617374653234364c696e654f6e650a50617374653234364c696e6554776f1b5b3230317e
```

With bracketed paste disabled, the ordinary composer refused the multiline draft without clearing it or adding bytes. The W01 replay exited `0` and left no processes or TCP listeners in its namespace.

## Production remains disabled

The fixture does not validate arbitrary photos or use Android's production SSH route. [#247](https://github.com/yDog-1/kelpi/issues/247) provides the opt-in installed operation with bounded PNG validation. [#248](https://github.com/yDog-1/kelpi/issues/248) tracks Android routing: prepare and submit must use the same verified StreamLocal channel and honor the saved-host connection lease, route authorization, and current Space membership. Do not substitute terminal paste, auto-install a bridge, or fall back to sending the caption by itself.
