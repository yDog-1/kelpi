# S04 terminal pane in the Android app

Kelpi's opt-in `:app` `terminal` build contains a Compose pane that attaches to an existing herdr terminal. The pane uses Kelpi's terminal attachment contract. The herdr-kt adapter opens the channel and translates SDK events before they reach the attachment code. The pane lives in `app/src/terminal`. The loopback-only activity and its manifest live in `app/src/s04Verifier`. The verifier requires Android's `DUMP` permission to launch and is not registered in ordinary debug or release builds.

There is one pane, one renderer, and one input queue per attachment. The receiver dispatches to Android Main and renderer state and lifecycle entry points check the main looper. The renderer's callback only has access to the thread-safe queue. Disposal cancels that queue before closing the renderer, so late output cannot reach the old writer or a replacement. Keyboard bytes use `DATA`; terminal-generated replies use `AUTOMATIC_INPUT`. Local layout changes request PTY resize. Remote resize only changes the local renderer.

This replaces the standalone consumer from [the S04 proof](https://github.com/yDog-1/kelpi/pull/29). Its [original replay](replay.txt) and screenshots remain as historical evidence. The standalone source and build recipe are available at commit `02953b8939471d34cac2f05d185ab6fe8334b0e1`.

## Build the renderer once

Review the [Android SDK terms](https://developer.android.com/studio/terms). Use an x86-64 Linux host with JDK 21 and an existing licensed SDK with platform 36, build-tools 36.0.0, NDK 28.2.13676358, and CMake 3.22.1. The SDK binaries must already run on your host. The script does not install or patch them. A working standard dev SDK without the NDK is enough for Gradle after publication.

Pass a local clone of [connectbot/termlib](https://github.com/connectbot/termlib) containing the commit in [`gradle/terminal-renderer.properties`](../../../gradle/terminal-renderer.properties):

```sh
export ANDROID_HOME=/absolute/path/to/sdk-with-ndk
export JDK21=/absolute/path/to/jdk-21
scripts/bootstrap-terminal-renderer.sh /path/to/termlib --accept-android-sdk-license
```

The bootstrap is offline by default. On a cold Gradle cache, add `--allow-gradle-downloads` to allow the upstream wrapper and Gradle to fetch dependency files. The script builds in an isolated clone. It applies the output-origin and close patch, the bracketed-paste getter patch, and the IME view factory patch in that order. It checks the patch hashes, the resulting source and native Git trees, and the ConnectBot Apache and libvterm MIT license hashes. It publishes the AAR and notices to `.terminal-renderer/`. Gradle checks the AAR hash and the notices before configuring the `terminal` variant. If publication is invalid or obsolete, move the directory aside and re-run the script. Do not commit the AAR or APK.

<a name="opt-in-to-production-packaging"></a>

## Prepare the production renderer

Ordinary debug and release builds require the production renderer publication. To prepare it, run the bootstrap command above with `--release` (this selects the renderer AAR variant; it does not sign the APK). It builds the upstream `lib:assembleRelease` variant into `.terminal-renderer-release/`, leaving the fixture publication in `.terminal-renderer/` untouched. Its receipt records the upstream commit, patched tree, variant, and resulting AAR SHA-256. Native debug metadata can differ between builds even when the source and toolchain pins match. Keep the receipt for the exact AAR you package. The original license files and modification notice are checked against the same pins as the fixture publication.

Build ordinary APKs with `./gradlew :app:assembleDebug` or `./gradlew :app:assembleRelease`. Both include the terminal pane, release AAR, and notices; missing or invalid renderer prerequisites fail the build without a renderer-free fallback. The ordinary launcher offers terminal access after connecting to a saved SSH host. The S04 verifier and S05/S06 development activities remain confined to their own variants. Follow the current [relay-free Core](../r01/relay-free-core.md) and [Pi chat](../r01/relay-free-pi.md) verification recipes to check the ordinary launcher, terminal, and chat.

The product renderer configurations use `app/gradle-production-terminal.lockfile` with strict dependency locking. When changing shared app dependencies, review and update the affected lockfiles. To update the production lock, run:

```sh
./gradlew :app:dependencies :app:assembleDebug \
  :app:assembleRelease :app:testDebugUnitTest --write-locks
```

To update development renderer configurations, bootstrap the development renderer AAR and run the relevant flags and tasks in a separate Gradle invocation, without ordinary APK tasks:

| Flag | Tasks |
| --- | --- |
| `-PkelpiTerminal=true` | `:app:assembleTerminal`, `:app:testTerminalUnitTest` |
| `-PkelpiS05=true` | `:app:assembleS05` |
| `-PkelpiS06=true` | `:app:assembleS06` |

Build the separate [D01/S03 fixture APK](../d01/README.md) in another Gradle invocation. The fixture, JVM-only, and development variant invocations do not produce ordinary APKs. Run `:app:lintRelease` before release.

## Build and replay the app

Use JDK 17 and Android SDK 36. The first build downloads herdr-kt from Maven Central. Once Gradle caches the dependencies, you can add `--offline`.

```sh
export JAVA_HOME=/absolute/path/to/jdk-17
export ANDROID_HOME=/absolute/path/to/sdk-with-platform-36
./gradlew -Pandroid.builder.sdkDownload=false \
  -Pandroid.aapt2FromMavenOverride="$ANDROID_HOME/build-tools/36.0.0/aapt2" \
  -PkelpiTerminal=true :app:testTerminalUnitTest :app:assembleTerminal
```

Start an API 36 x86_64 emulator with a new private AVD whose name starts with `s04view`, and a private ADB server on a nondefault port. Install Python 3.11 or later, OpenSSH, ImageMagick (`magick`), and `hc` 0.1.23. Set the following example ADB port, emulator serial, AVD name, and output path to match your setup:

```sh
PYTHONDONTWRITEBYTECODE=1 python3 docs/evidence/s04-view/drive.py \
  --adb "$ANDROID_HOME/platform-tools/adb" --port 20571 \
  --serial emulator-20582 --avd s04viewintegrated \
  --apk app/build/outputs/apk/terminal/app-terminal.apk \
  --output /tmp/s04-integrated-replay
```

The driver checks the APK's four native libraries against the local AAR and verifies the packaged notices. It refuses another device on the ADB server, the wrong AVD, and a preinstalled verifier. It starts a disposable Core and a key-only SSH server, then routes the emulator's loopback traffic to that fixture. The driver removes its APK and reverse rule and writes screenshots and synthetic traffic to the new output directory. Do not use the verifier or traffic recorder with a production host.

## Scope and S05 handoff

The [integrated replay record](integrated-replay.txt) covers a terminal-only shell and alternate-screen TUI, two viewers on one PTY, and preserving the original terminal and process across detach and reattach. Core 0.1.23 only delivers resize notifications to observers. The replay injects one inbound `RESIZE` into the private relay to exercise that Android code path; it does not claim Core sends it to the active viewer. These checks do not establish IME or physical-device compatibility, background behavior, exact multi-viewer redraw, or network reconnect.

S05 owns the one-host development flow, selection of the live session, chat/terminal switching on the same `TerminalTarget`, and reconnect with an unknown send outcome and no replay. It should call `TerminalPane` in the opt-in app build with the established session and remove the verifier activity from any app distributed beyond the fixture. Verify the complete flow with a second herdr client attached. S04 does not add those routes, a connection manager, or saved credentials.
