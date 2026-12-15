# ConnectBot output origin and close candidate

`connectbot-origin-close.patch` applies to ConnectBot termlib commit `e3f4bdc3b3b5563fee54b0eca4b50d0e611bfd07`. The patch SHA-256 is `cdf3ffe5eb08ab68ef8fe466379c9039d6a4c17d513a3c28b3c918868351e227`. It is a source candidate, not an integrated Kelpi renderer.

The native callback marks output generated while processing terminal input as `TerminalReply`. Keyboard dispatch produces `Keyboard`. The origin travels with the bytes before the handler posts them. `TerminalEmulator.close()` prevents new native use and serializes destruction with in-flight native calls. An already executing callback is not cancelled. `onOutput`, when set, replaces the legacy origin-blind callback.

`replay.txt` records a fresh-clone build and four tests on a private x86_64 API 36 emulator. The tests check a queued terminal reply and keyboard event, resize and its effect on a cursor-position reply, repeated close before use, and concurrent input and close. A race test does not prove all possible interleavings. The close-before-use test does not observe native allocation. Host unit tests were not run because the scratch host CMake setup could not find JNI AWT and JVM libraries.

This does not complete S04. The custom interface, terminal-only session, live herdr transport, and physical-device behavior remain unverified.

## Reproduce

Use a private booted API 36 emulator on an isolated ADB server. The script installs a test APK on the serial you provide. It creates a new source clone and does not change the baseline checkout. This run used the repaired scratch SDK from `/tmp/kelpi-s04-origin-probe/sdk`, copied to `/tmp/kelpi-s04-instrumentation/sdk`. The SDK repair and baseline build are recorded in `/tmp/kelpi-s04-origin-probe/reproduce-baseline.sh` and `reproduce.log`. Gradle dependencies may require network access.

```sh
export ANDROID_HOME=/tmp/kelpi-s04-instrumentation/sdk
export JAVA_HOME=/nix/store/74icc1j3bvsjqs51mih1qh9gafawpdq2-openjdk-21.0.13.0.2+1
export ADB=/tmp/kelpi-sdk-root/platform-tools/adb
export ANDROID_ADB_SERVER_PORT=5039 ANDROID_SERIAL=emulator-5580
export AAPT2=/tmp/kelpi-sdk-root/build-tools/36.0.0/aapt2
export BASELINE_SOURCE=/tmp/kelpi-s04-origin-probe/source
bash docs/evidence/s04/run-origin-test.sh
```

The run used an API 36 Google APIs x86_64 AVD under `/tmp/kelpi-s04-instrumentation/avd` and the emulator in `/tmp/kelpi-sdk-root/emulator`. Its ADB server and emulator were separate from user devices. The test manifest adds the Android test libraries only to the disposable test build.
