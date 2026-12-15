# ConnectBot output origin and close candidate

`connectbot-origin-close.patch` applies to ConnectBot termlib commit `e3f4bdc3b3b5563fee54b0eca4b50d0e611bfd07`. Its SHA-256 is `927ded31bd8cce6677b554950b35e2105afd8f7cd9eed29b0b7b8cbc74dc28bf`. It is a source candidate, not an integrated Kelpi renderer.

The native callback marks output generated while processing terminal input as `TerminalReply`. Keyboard dispatch produces `Keyboard`. The origin travels with the bytes before the handler posts them. `onOutput`, when set, replaces the legacy origin-blind callback.

`TerminalEmulator.close()` prevents new native use and serializes destruction with in-flight native calls. Queued handler callbacks check whether the terminal is closed. That check is not atomic with invocation: a callback that passed the check can start or finish after close returns. Close does not wait for foreign callbacks, and does not invoke them under the lifecycle lock. Pending snapshot processing ignores the specific closed-terminal exception, not unrelated `IllegalStateException`s.

`replay.txt` records a fresh-clone build and five tests on a private x86_64 API 36 emulator. The tests cover queued terminal reply and keyboard output, resize and a cursor-position reply, repeated close before use, concurrent input and close, and a running callback that completes after close. The replay used a different diff encoding. Both encodings produce the same patched source tree `9cf4d2ec32657516dcf74d0ca00b71f3fb17a59f`. The race test does not prove all interleavings. The close-before-use test does not observe native allocation. No test injects an unrelated exception during the close race. Host unit tests were not run because the scratch host CMake setup could not find JNI AWT and JVM libraries.

This does not complete S04. The custom interface, terminal-only session, live herdr transport, and physical-device behavior remain unverified.

## Source notices

The patch modifies five files from ConnectBot termlib, copyright 2025 Kenny Root, under the [Apache License 2.0](CONNECTBOT-APACHE-2.0.txt). Each changed source file retains its original header and identifies the modification. The pinned tree has no `NOTICE` file. The patch does not modify or include libvterm source. A distribution containing libvterm, including a compiled library, must retain the complete MIT license and copyright notice in the pinned source at `lib/src/main/cpp/libvterm/LICENSE`.

## Reproduce

Use JDK 21, a working Android SDK and a private booted API 36 emulator on an isolated ADB server. The script installs and removes its test APK on the specified emulator. It refuses an emulator on the default ADB port or one where its test package is already installed. It clones the pinned baseline and does not modify it. Gradle dependencies may require network access.

```sh
export ANDROID_HOME=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-21
export ADB="$ANDROID_HOME/platform-tools/adb"
export ANDROID_ADB_SERVER_PORT=5039 ANDROID_SERIAL=emulator-5580
export AAPT2="$ANDROID_HOME/build-tools/36.0.0/aapt2"
export BASELINE_SOURCE=/path/to/connectbot-termlib-checkout
bash docs/evidence/s04/run-origin-test.sh
```

Choose an unused ADB server port and emulator serial. The test manifest adds Android test libraries only to the disposable test build.
