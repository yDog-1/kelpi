# Issue #123: completed Pi reply after SSH reconnect

**Draft replay. The baseline run stopped during Android setup.** No run has reached the TCP cut or reply recovery. Before using this check as regression evidence, verify that the baseline fails at reply recovery and that the fixed APK passes. `replay.sh` and `guest.nix` derive from the W01 harness. Consolidate the shared setup before merging.

The intended check uses the ordinary launcher, a fresh emulator, a disposable NixOS SSH/Core host, one real Pi with the production bridge, and a local synthetic model. It sends a unique prompt, backgrounds the app, releases the model, independently waits for a completed Pi journal entry, cuts the owned TCP proxy, and verifies automatic reconnection and the visible reply on the same Pi. The guest observer compares the Core address, PID, process start ticks and Pi session ID before and after. It counts matching bridge prompt records and assistant journal records, plus model invocations. Those independent counts show no duplicate **accepted execution**, not necessarily that no duplicate prompt request was sent on the wire. JVM bridge prompt-count assertions cover that separate boundary; this replay does not infer RPC ordering or retry counts from them.

## Work-in-progress command

Review the [isolation guide](../test-isolation.md) and [W01 prerequisites](../w01/android-core/README.md), including the Android SDK terms. Supply locally realized inputs; do not use a shared emulator, host, or credentials. The image path is the directory containing `system.img`, not its enclosing Nix package. The APK digest must be recorded independently.

```sh
# From the repository root, set these to locally realized inputs.
export W01_NIXPKGS=/nix/store/REPLACE-nixpkgs-source
export W01_CORE=/nix/store/REPLACE-herdr-core-0.1.23
export W01_PI=/nix/store/REPLACE-pi-1.10.0
export W01_PYTHON=/nix/store/REPLACE-python3
export ANDROID_HOME=/path/to/android-sdk
export W01_EMULATOR=/path/to/emulator
export W01_IMAGE=/path/to/system-images/android-36/default/x86_64
export W01_APK_SHA256=REPLACE_WITH_RECORDED_SHA256
bash docs/evidence/issue-123/replay.sh /path/to/app-debug.apk
```

The recorded baseline APK was supplied as built from `1176653`; the digest identifies its bytes, not independently verified source provenance. Set the APK path and independently recorded digest for a different build. The command builds only locally with substitutes and remote builders disabled. It verifies the private namespace and device boundaries before use and removes owned scratch after shutdown. Do not weaken these checks to bypass a startup failure.

## Baseline setup result

The ordinary baseline APK launched on API 36 (`BE2A.250530.026.D1`) with private ADB, a disposable guest, and one independently observed live Core terminal. Reusing the W01 setup driver verified the serial-derived host fingerprint in Kelpi and generated a new client public key. After **Save & Connect**, the expected terminal address did not appear in the app before the UI lookup expired. The cause is unknown. No prompt was sent, and the fixed APK was not driven.

The emulator and guest acknowledged shutdown. The in-namespace cleanup check still saw one process and fell back to PID 1 exit. The owned scratch was removed. Bash and Python syntax checks do not establish the Android/Pi result.
