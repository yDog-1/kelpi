# K02 backup fixture

This isolated debug APK compiles the actual `HostProfileStore` source. Its synthetic package `jp.ydog.kelpi.k02backup` enables Android backup; it does not change Kelpi's app or backup settings. `seed` writes a positive `filesDir` canary, a negative `noBackupFilesDir` canary, and a synthetic profile through the store. `verify` requires the positive canary to have returned and both negative controls to be absent. A missing positive is a failure, not proof of exclusion. The fixture makes no claim about restoring Keystore keys or the production app.

## Focused R01/K02 ordinary APK storage verification

This run boundary applies only to storage verification of the current ordinary Kelpi APK on API 26 and API 36. It does not change R01 operator checklist items 1–5 or any key storage, log, backup, or positive restore requirements. Follow the [manual test isolation guide](../../test-isolation.md) when preparing the environment.

### Setup

Obtain an explicit, exclusive, disposable lease before any emulator or ADB work. Use a private network namespace with only loopback and no routes beyond loopback. Keep out processes that are not needed for the leased run. Use a dedicated private ADB server with exactly one leased emulator. Do not use shared ADB, a shared or production device, a cloud account, a physical device, or production credentials. Use only disposable SSH inputs that no real host trusts. Do not make a real SSH connection.

Verify the private ADB server listener and the emulator transport and console separately. Match the selected serial, transport, and console to the leased QEMU process identified at launch. Stop if targeting or ownership is ambiguous. Check IPv4 and IPv6 listeners. Reject wildcard and non-loopback binds. Beyond the verified ADB server, emulator transport, and emulator console, allow an extra listener only if the exact leased QEMU process holds it exclusively. The only exceptions are the Appium API held by the leased Appium process and the single UiAutomator2 `systemPort` forward held by the private ADB server and mapped to the selected guest. This is the only port mapping allowed. Do not use Inspector ancillary ports, other ADB forwards or reverses, or QEMU `hostfwd`. Do not expose these connections outside the namespace.

Use Appium and UiAutomator2 for GUI actions and assertions when available. Select the leased guest explicitly and use the private ADB server. Appium may start the dedicated AVD or attach to the already leased emulator. Direct owned ADB is appropriate for installation, LocalTransport controls, force-stop when needed, artifact inspection, and scoped observations. If Appium cannot perform a step, use the direct emulator UI and owned ADB under the same boundary and collect the same evidence. No additional headless runner is required.

### Check

Run separately on API 26 and API 36 with the exact ordinary APK intended for the check, not a fixture or test-only launcher. Record its commit, digest, package, version, launcher, and device image. Inspect the APK and manifest as described in the [ordinary APK check](../../r01/APK-CHECK.md). Through the normal UI, save a synthetic host and credential, then force-stop and reopen the app. Generate the key in the app or import it through the guest's private file picker. Never pass private key bytes in Appium requests or allow the tooling to log them. Do not collect raw UI captures or export raw app files or device logs. Confirm the saved profile survives the cold reopen. Scan scoped app storage and logs for the synthetic credential and key material, and record only the check results.

Use LocalTransport and the synthetic backup fixture as independent controls. Disable auto-restore and confirm it is off. After a fresh install, confirm the canaries and profile are absent before explicit restore. Then confirm the same restore set returns the positive `filesDir` canary, while the fixture's `noBackupFilesDir` canary and profile remain absent. For the ordinary APK, confirm that backup is refused and that an explicit restore succeeds with zero packages restored. Confirm the saved profile and credential are absent before and after that restore. A failed or missing positive control cannot prove exclusion.

### Cleanup and evidence

Record setup, product checks, and cleanup separately. Record failures and unverified steps without secret material or raw private captures. Remove only resources owned by the run, including the Appium session and its forward, staged inputs, installed test packages, emulator, and private ADB server. Verify cleanup and discard the disposable guest and inputs. Do not reuse a failed lease.

The fixture commands below and `guard.sh` do not implement this ordinary APK procedure or verify its full lease boundary. The strict headless script, if used, is an optional legacy path; its four human acknowledgements apply to that script, not to Appium or the product check. Do not assume that script permits Appium forwarding. The recorded API 36 results do not establish current ordinary APK storage behavior on either API.

## Offline build for the API 36 fixture

Build the synthetic fixture, not the ordinary APK. From the repository root, with the local JDK and validated SDK available:

```sh
export JAVA_HOME=/nix/store/3wjagmg92qd8i4sn8qqgv74781iwgag7-openjdk-17.0.21.1+2
export ANDROID_HOME=/tmp/kelpi-s04-sdk-no-ndk-499710
./gradlew --offline --project-dir docs/evidence/k02/backup :assembleDebug \
  -Pandroid.aapt2FromMavenOverride="$ANDROID_HOME/build-tools/36.0.0/aapt2"
sha256sum docs/evidence/k02/backup/build/outputs/apk/debug/kelpi-k02-backup-debug.apk
```

The staged APK is in the ignored build directory, not versioned. Inspect the APK's package and merged manifest before use. The guarded run below used the APK with SHA-256 `fa769d008a028fd808a891248f7965b62a7df4d54d34018940eb1334da4d8d44`. A rebuild can produce a different digest.

## Private lease for the API 36 fixture commands

Do not boot an emulator or run ADB until the operator expressly grants a private lease. Use only a disposable API 36 emulator, a dedicated private ADB server, and a network namespace containing only loopback. Do not add a cloud account or use a production or physical device. Start the leased emulator and its private ADB server in that namespace. Identify their actual process IDs from the launch, not unrelated processes. Keep other processes out of the namespace throughout the run.

Run the fixture runner inside that namespace after the emulator is ready. Use these commands only with the synthetic fixture APK:

```sh
export PATH="$ANDROID_HOME/platform-tools:$PATH"
export K02_ADB_SERVER_PORT=<private-port-not-5037>
export ANDROID_SERIAL=emulator-<console-port>
export K02_EMULATOR_PID=<emulator-process-pid>
export K02_ADB_SERVER_PID=<adb-server-process-pid>
docs/evidence/k02/backup/run.sh docs/evidence/k02/backup/build/outputs/apk/debug/kelpi-k02-backup-debug.apk
```

The guard requires `/proc/1/ns/net` to be readable and different from the runner's namespace. Some unprivileged `unshare -Urn` environments deny that read; the guard fails closed there. The guarded run used a private PID and mount namespace with a PID 1 supervisor in the original network namespace. The supervisor started the emulator worker in a nested network namespace and waited for it. The worker brought up `lo` and ran the private ADB server, emulator, and unchanged guard in the nested namespace. Do not bypass the guard.

The guard checks the namespace, the ADB server listener and device list, the target's emulator property, and the selected `com.android.localtransport/.LocalTransport`. It does not select a transport. The supplied emulator PID is checked for namespace membership, not bound to the selected serial. The lease owner must establish that the PID belongs to the selected emulator. The runner checks the guard before global backup-manager operations and package backup and restore requests. A private ADB port alone does not provide network isolation or prevent another process with namespace access from connecting between checks.

The runner inspects the APK package using `ANDROID_HOME/build-tools/36.0.0/aapt` before contacting the device. It requires the package-manager query to return empty output, and refuses an installed fixture or any unexpected output. The hermetic test models a missing package as empty output; that response has not been independently verified on a device in this revision. An unconfirmed install can leave data on the leased AVD. The runner reports that possibility and does not claim cleanup ownership. It disables auto-restore, checks that app data is empty after reinstall, and requires the restore to return a fresh per-run positive canary while excluding both negative controls. It requires package and overall backup success and an exact successful restore status. The runner attempts to uninstall the fixture it installed. It reports a cleanup failure or a skipped cleanup if the guard fails, and preserves an earlier failure status. Preserve its output as evidence. A failure, including a missing positive control, is not proof of exclusion. The runner changes backup settings on the disposable emulator. The lease owner remains responsible for those settings, the emulator, and the ADB server.

Run the hermetic fault tests without an emulator:

```sh
python3 -m unittest discover -s docs/evidence/k02/backup -p 'test_*.py'
```

## Guarded API 36 result

The [guarded run log](api36-guarded-localtransport.log) records a successful run on a disposable AOSP API 36 x86_64 emulator. The emulator reported API 36. The system image's `build.prop`, inspected on the host, identifies Android 16 and `ro.system.build.fingerprint=Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys`. The fingerprint was not queried from the running device.

The ADB server used a dummy `--one-device` value and port 22768. The only listed device was `emulator-22770`. The worker waited for transport registration after boot. The already-selected transport was LocalTransport. Earlier immediate queries on both Google APIs and AOSP images returned `No transports available`, and the guard stopped those runs before installation.

The run seeded a per-run positive `filesDir` canary and negative `noBackupFilesDir` canary and profile. After successful backup, uninstall, and reinstall with auto-restore disabled, the fresh check passed. Explicit restore returned `restoreFinished: 0`. The verification required the positive nonce to return and both negative controls to remain absent. The runner reported successful fixture cleanup and `PROOF_PASS`. The emulator and private ADB server exited after the run.

This result applies to the synthetic package and this emulator only. It does not prove backup behavior on other Android versions or devices, or for the final app manifest. It does not establish Keystore key restoration or complete K02.

## Ordinary debug app on API 36

The [combined run log](api36-debug-app.log) records the fixture and the ordinary Kelpi debug APK in the same isolated emulator session. The retained candidate was based on commit `6b6069cd762517a22b1343453d1e01757b4cfa75`. Its debug APK has SHA-256 `181463921b44bad3fa622e3a9f56e043ea2f6c073afce5d9aaf935c50303f97b`. The retained candidate matches the commit's tracked files except `gradlew.bat`. The run used the unchanged `guard.sh` and invoked `run.sh` with the fixture APK, followed by `bash "$d/probe.sh" "$apk" "$backup/guard.sh"` for the app. The [retained probe](api36-debug-probe.sh.txt) was a one-off script, not the fixture runner.

The fixture's positive `filesDir` canary returned after explicit restore, while its negative controls stayed absent. The fresh-install check passed before restore. The fixture reported `PROOF_PASS` and successful package cleanup.

For `jp.ydog.kelpi`, the local package manager reported `DEBUGGABLE` and no `ALLOW_BACKUP`. A fresh non-secret canary was written to `filesDir` and read back. The package backup request reported `Backup is not allowed`, although the overall backup command exited successfully. After uninstall and reinstall with auto-restore disabled, the canary was absent. Explicit restore reported `restoreStarting: 0 packages` and the canary remained absent. The guard passed before the guarded operations, and the probe reported successful app package cleanup. The worker reported a successful exit and attempted to stop the emulator and private ADB server.

This result is limited to this debug APK and API 36 emulator with LocalTransport. It does not establish behavior for a production-signed APK, physical device-to-device transfer, eligible-package filtering, actual private keys, or Android 26.

## Historical API 36 result

The [historical run log](api36-localtransport.log) reports a positive `filesDir` canary and absent `noBackupFilesDir` canary and profile after an explicit LocalTransport restore. Auto-restore was disabled before uninstall and reinstall. The [historical run script](api36-run.sh.txt) records the commands used, not a reusable runner. Its guard can accept failed or empty namespace queries, and its result checks and cleanup do not meet the stricter requirements for a rerun. The recorded result is therefore not conclusive evidence of backup exclusion. The log says cleanup ran, but does not establish successful cleanup.

This result applies to the synthetic package and this emulator only. It does not prove backup behavior on other Android versions or devices, or for the final app manifest. It does not establish Keystore key restoration or complete K02.
