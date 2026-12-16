# S04 terminal pane in the Android app

Kelpi's opt-in `:app` `terminal` build contains a Compose pane that attaches to an existing herdr terminal. It uses the app's pinned herdr-kt SDK, `TerminalTarget`, and `TerminalAttachmentOwner` directly. No session adapter is copied into a second app. The pane lives in `app/src/terminal`; the loopback-only activity and its manifest live in `app/src/s04Verifier`. The verifier requires Android's `DUMP` permission to launch. It is not registered in ordinary debug or release builds. `MainActivity` is unchanged.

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

The bootstrap is offline by default. On a cold Gradle cache, add `--allow-gradle-downloads` to allow the upstream wrapper and Gradle to fetch dependency files. The script builds in an isolated clone, checks the patch hash and both resulting Git trees, verifies the original ConnectBot Apache and libvterm MIT license hashes, and publishes the AAR and notices to `.terminal-renderer/`. Gradle checks the AAR hash and the notices before configuring the `terminal` variant. If publication is invalid or obsolete, move the directory aside and re-run the script. Do not commit the AAR or APK.

## Opt in to production packaging

The normal debug and release builds do not include the renderer by default. To prepare a separate release publication, run the bootstrap command above with `--release`. It builds the upstream `lib:assembleRelease` variant into `.terminal-renderer-release/`, leaving the fixture publication in `.terminal-renderer/` untouched. Its receipt records the upstream commit, patched tree, variant, and resulting AAR SHA-256. Native debug metadata can differ between builds even when the source and toolchain pins match. Keep the receipt for the exact AAR you package. The original license files and modification notice are checked against the same pins as the fixture publication.

Build with `-PkelpiProductionTerminal=true` to add the terminal pane, the release AAR, and their notices to the ordinary debug and release variants. This does not add a launcher or connect the pane to the app. The S04 verifier and S05/S06 development activities remain confined to their own variants. Until K03 adopts the pane, leave the option off for ordinary builds.

The production option uses `app/gradle-production-terminal.lockfile` with strict dependency locking. Ordinary builds still use `app/gradle.lockfile`. When changing shared app dependencies, update both lockfiles and build both modes. To update the production lock, run:

```sh
./gradlew -PkelpiProductionTerminal=true :app:dependencies :app:assembleDebug \
  :app:assembleRelease :app:testDebugUnitTest --write-locks
```

To update the fixture configurations in that lockfile too, bootstrap the fixture AAR. Add the fixture flags and their assemble and test tasks to the same command. Do not skip release lint.

## Build and replay the app

Use JDK 17. Publish the pinned herdr-kt Android artifact before building if `.herdr-maven/` is not present. This is the normal Kelpi SDK bootstrap and may fetch Gradle dependencies. The following app command assumes the Kelpi Gradle wrapper distribution and dependencies are already cached; for a cold cache, explicitly allow downloads by running it without `--offline`.

```sh
export JAVA_HOME=/absolute/path/to/jdk-17
export ANDROID_HOME=/absolute/path/to/sdk-with-platform-36
scripts/publish-herdr-kt.sh /path/to/herdr-kt
./gradlew --offline -Pandroid.builder.sdkDownload=false \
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
