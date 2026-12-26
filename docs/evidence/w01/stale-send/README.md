# Verify stale Space sends with live Pi

Run this check with the ordinary Kelpi debug APK, a fresh API 36 emulator, and a disposable SSH guest. The guest runs real Core, Herdr App, and interactive Pi with the repository bridge. A loopback model gives each synthetic prompt a distinct reply. Follow the [Android-Core replay prerequisites](../android-core/README.md), the [test isolation guide](../../test-isolation.md), and the [Android SDK terms](https://developer.android.com/studio/terms).

## Replay

Build the ordinary APK in a clean checkout. Keep the fixture and development variant flags off. Prepare the [production renderer publication](../../s04-view/README.md#opt-in-to-production-packaging), and use the SDK and pinned dependencies from the development shell.

```sh
nix develop --offline --command ./gradlew --offline :app:assembleDebug
```

Supply the following local Nix store inputs. Obtain the pinned packages and realize the guest build dependencies before the run. The replay disables substitutes and remote builders, but does not put the host Nix daemon in its private network namespace.

```sh
export W01_NIXPKGS=/nix/store/k4kd569zprh4iiyhjdj9dr75q4c76nia-agx186f1zsr1bwdq57bf1mcz1x4nr7x7-source
export W01_CORE=/nix/store/2k6wivdphwnlliai1df0csgx96syiljw-herdr-core-0.1.23
export W01_HERDR=/nix/store/2mjqsa7ksv1y9gl8xx4x3qqn1wyn19yn-herdr-desktop-0.1.21
export W01_PI=/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0
export W01_PYTHON=/nix/store/9qkpw9669q6w9nl6bmh2k35nq76i52nf-python3-3.13.18
export W01_XVFB=/nix/store/l6m31fblckwsq4nbqpcwq23zhw8alga2-xvfb-21.1.25
export W01_MESA=/nix/store/x1yrdhwasbwp1m6f02m4s6hy3nj4znkl-mesa-26.3.2
export W01_EMULATOR=/nix/store/7dmnnlj1wsc78fwmirdr7vzr2l4hrxwy-android-sdk-emulator-37.3.9/libexec/android-sdk/emulator/emulator
export W01_IMAGE=/nix/store/3x7d9bx21ir9pm8hq7m4w0x1fiz4k4sv-androidsdk/libexec/android-sdk/system-images/android-36/default/x86_64
nix develop --offline --command bash docs/evidence/w01/stale-send/replay.sh app/build/outputs/apk/debug/app-debug.apk
```

For a different APK, record its source revision and digest, and pass that digest as `W01_APK_SHA256`. A digest identifies the APK bytes; it does not establish build provenance. Use a new lease after any failed run.

1. Confirm that Kelpi shows the guest host fingerprint. Connect with the disposable key generated in Kelpi. Open the Pi terminal in the Space created in Herdr App. Send a control prompt and check the matching reply, model request, and Pi session entry.
2. Enter a second prompt and keep it as a draft. Delay one genuine background `terminal.list` response on Kelpi's Core connection so the screen does not refresh before the attempt. Park the Pi terminal through Herdr App. Verify the current layout no longer lists the terminal in that Space and that the original Pi is still live.
3. Tap the enabled **Send** in the stale selection. Send-time `terminal.get` and `doc.get` replies come from Core unchanged. Require **Send failed.** and the exact reason **Space membership unverified. To send directly, select the agent in All terminals.** The generic layout warning or a cleared selection does not pass.
4. Confirm the draft remains and neither Pi nor the model received it. Release the delayed response and select the same Pi under **All terminals**. Verify the original draft is unchanged, append `directmarker`, and confirm no delivery before tapping **Send**. Require the marked reply and one delivery to the original Pi. Check again after six seconds. The marker distinguishes the deliberate send from any unmarked delivery of the stale draft.

## Check the evidence reader offline

```sh
python3 -B -m unittest discover -s docs/evidence/w01/stale-send -p test_fixture.py
```

These tests check nested Space membership, delivery counts from the Pi transcript and model log, and rejection when Pi identity changes. They do not run Android or hold the membership notification on the published SDK's subscription channel. [#188](https://github.com/yDog-1/kelpi/issues/188) tracks that ordinary-APK replay.

## Result

The ordinary APK built from `b80996d` had SHA-256 `116443b62457a2eaadaf5d4b7aba5c9824b79311f6286e5eb825915b3e5e3a7e`. The run used API 36 image `BE2A.250530.026.D1`, emulator 37.3.9, Core 0.1.23, Herdr App 0.1.21, Pi 1.10.0, and herdr-kt 0.3.0.

| Observation | Matching model requests | Matching Pi session entries |
| --- | ---: | ---: |
| Control prompt from the Space | 1 | 1 |
| Staged prompt three seconds after the exact stale-send refusal | 0 | 0 |
| Staged prompt after selecting the same Pi in All terminals, before Send | 0 | 0 |
| Marked draft after an explicit Send in All terminals | 1 | 1 |
| Either form of the staged prompt six seconds after the explicit send check | 1, marked | 1, marked |

Kelpi showed **Sending…**, then the exact rejection above, with the draft intact. The guest recorded the unchanged Core document reply with the parked terminal absent. The explicit send produced the prompt-specific answer on Android. Pi's PID and start time remained unchanged. The replay exited `0`. The guest, emulator, and ADB server stopped, no processes or TCP listeners remained in the private namespace, and the owned scratch was removed.

Two earlier runs without the delayed response found the selection gone at the first post-tap inspection. Those runs did not establish that the app received the stale action. The passing run covers membership already changed at send time. It does not establish atomicity if the desktop changes membership after the send-time read, and it does not cover physical Android hardware.
