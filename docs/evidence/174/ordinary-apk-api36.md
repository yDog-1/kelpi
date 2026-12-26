# API 36 pane routing and draft refresh for #174

On 2026-12-26 UTC, the ordinary debug APK opened the intended shell PTY from the pane map. A separate desktop layout change preserved the selected Pi, its exact unsent draft, and composer focus. The stale attach check passed in the JVM test. It was not exercised on Android.

## APK and environment

- Source: `ad3f420a250741599e5ac4d4c328f4e6ddc40ee9`. The build used a fresh `git archive` of this commit and its matching `.terminal-renderer-release` publication. The renderer AAR SHA-256 was `0b8827b20d41dd71eaaeebf7c06f4a9f4fd6c247aa270fbc532c538c7bac3c39`.
- Ordinary `:app:assembleDebug` APK SHA-256: `ad6c471aefd8bcca3a4126580e4522bcccdf71d33f6a866b98caea93a2cc56d0`. The fresh build in the pinned Nix shell was byte-for-byte identical to the APK installed in the guest. The build used JDK 17.0.21.1, Android SDK 36, and SDK build-tools 36.0.0 AAPT2 `2.20-13193326`.
- [APK inspection](../r01/APK-CHECK.md) passed in `--release --product-renderer` mode against the same publication. This was a debug APK check, not a release signing check.
- Disposable x86_64 emulator: Android 16, API 36, build `BE2A.250530.026.D1`, emulator `37.3.9.0`. Disposable SSH guest: Core `0.1.23`, Herdr App `0.1.21`, and Pi `1.10.0` with a loopback model.

To repeat the build, prepare the [production renderer](../s04-view/README.md#prepare-the-production-renderer) in a fresh archive of the source commit. Run these commands in the pinned Nix development shell with the SDK terms accepted:

```sh
AAPT2="$ANDROID_HOME/build-tools/36.0.0/aapt2"
APK=app/build/outputs/apk/debug/app-debug.apk
./gradlew --offline --no-build-cache -Pandroid.aapt2FromMavenOverride="$AAPT2" :app:assembleDebug
python3 -B docs/evidence/r01/check-apk.py --release --aapt2 "$AAPT2" \
    --product-renderer .terminal-renderer-release "$APK"
sha256sum "$APK"
```

## Live observations

The run used a scratch copy of the [W01 replay](../w01/stale-send/README.md). It retained the private user, network, PID, and mount namespace checks, private procfs and `/tmp`, loopback-only routing checks, and private ADB server ownership check. It used neither shared ADB nor a production host. The scratch changes added only a test shell and observations. They did not change the product, shipped replay, or Core layout messages Kelpi received.

1. Connect through the ordinary launcher to the disposable SSH host. Select Pi `t2` in **W01-Alpha**. Enter `draft174 e2d10fa62692 Exact` and leave the composer focused. Do not tap **Send**.
2. On the guest, rename the selected Space to **W01-Alpha-Refreshed** with Herdr App `space.rename`. Core's `herdr-app` document went from version 2 to 3. Both the Space ID and terminal membership were unchanged. The renamed Space appeared in Kelpi without any Android input between the two composer observations. The same `t2` was selected and independently had the same PID and process start time. Android UI automation read the exact same draft in the composer, with `focused=true` before and after the refresh. The Pi screen was unchanged, the Pi session contained no bridge prompt, the model logged zero requests, and the shell input log was empty.
3. Dismiss the keyboard, open **Show pane map**, and tap the `t1` row in the renamed Space. The disposable shell had verified that its input and output were a PTY. A separate Core client had observed its unique startup marker on `t1`, not on `t2`. The startup marker was not found in the Android UI XML, so the pane label and XML did not establish renderer output. Instead, use the pane's **Keyboard** control and inject the distinct token `pty174242a7b21f26f` followed by Enter. The shell process logged exactly that one input line on `t1`. Both Core process identities stayed unchanged. The Pi screen stayed unchanged and no Pi bridge prompt or model request appeared.
4. Return to chat. The same Pi and exact draft were still present. The composer was not focused after this deliberate navigation. This is separate from the observed focus retention during the layout refresh.

The replay exited 0, uninstalled the APK, stopped the guest services and emulator, found no processes or TCP listeners left in the private namespace, and removed its owned guest scratch directory.

## Stale attach regression

`:app:testDebugUnitTest --tests '*SpaceBrowserTest'` passed all eight tests. `paneMapRejectsRemovedAndReboundRoutesWithoutChangingDraftOnRefresh` verifies that a previously admitted pane route whose pane is removed or rebound fails with `PaneUnavailable` before the delegate attach opens. It also covers valid direct and restored pane attaches. The ordinary Android UI did not provide a deterministic way to pause the attach between admitting the route and opening it. This run did not try to infer rejection from a timed tap.
