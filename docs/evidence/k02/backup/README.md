# K02 backup fixture

This isolated debug APK compiles the actual `HostProfileStore` source. Its synthetic package `jp.ydog.kelpi.k02backup` enables Android backup; it does not change Kelpi's app or backup settings. `seed` writes a positive `filesDir` canary, a negative `noBackupFilesDir` canary, and a synthetic profile through the store. `verify` requires the positive canary to have returned and both negative controls to be absent. A missing positive is a failure, not proof of exclusion. The fixture makes no claim about restoring Keystore keys or the production app.

## Focused R01/K02 ordinary APK storage verification

This run boundary applies only to storage verification of the current ordinary Kelpi APK on API 26 and API 36. It does not change R01 operator checklist items 1–5 or any key storage, log, backup, or positive restore requirements. Follow the [manual test isolation guide](../../test-isolation.md) when preparing the environment.

### Setup

Use a trusted test host with no concurrent actors that can alter the test. Create a clean, disposable named AVD for each run. Record the AVD name, API, ABI, and exact system image. Reserve it for exclusive test use. Do not manipulate other attached devices. Record how the emulator was launched and how its serial identifies that AVD. Target that serial explicitly for every device operation. Stop if device provenance or targeting is ambiguous.

Keep host control ports, including ADB and Appium, on loopback. Before the test, check the selected device for unrelated ADB forwards and reverses. Stop if any are present. Normal ADB and Appium connections for the test are allowed. Do not use an account, cloud transport, host SSH service, real secrets, or any other external service. Use synthetic inputs that no real host trusts. Do not make an SSH connection. Before the product check, turn off guest mobile data and Wi-Fi, or demonstrate an equivalent block on guest external connectivity. Confirm the block remains effective throughout the check.

On stock API 26, use Android Settings to turn on **Airplane mode**. Before continuing, verify that Wi-Fi is off, cellular data is disconnected, and the guest has no active network.

Use Appium and UiAutomator2 for GUI actions and assertions when available. Appium may start the named AVD or attach to the identified emulator. Use explicitly targeted ADB for installation, backup controls, force-stop, and scoped inspection. If Appium cannot perform a step, use the emulator UI and targeted ADB under the same controls. Collect the same evidence. Do not create an app test automation suite.

### Check

Run separately on API 26 and API 36 with the exact ordinary APK intended for the check, not a fixture or test-only launcher. Record its commit, SHA-256, package, version, and launcher. Record the fixture APK SHA-256 and the versions of the emulator, Android SDK tools, ADB, Appium, and UiAutomator2 used. Inspect the APK and manifest as described in the [ordinary APK check](../../r01/APK-CHECK.md). Through the normal UI, save a synthetic host and credential, then force-stop and reopen the app. Generate the key in the app or import it through the guest's private file picker. Never pass private key bytes in Appium requests or allow the tooling to log them. Do not collect raw UI captures or export raw app files or device logs. Confirm the saved profile survives the cold reopen. Scan scoped app storage for the synthetic credential and key material. Record only the check results.

Start the scoped log observation before the credential is first generated or staged. Keep it running through the final ordinary restore and absence checks. Verify both boundaries with unique non-secret markers and check that the collector stayed connected, read complete records, and reported no gaps, suppression, truncation, or timeout. Check the captured records for test key markers without retaining or exporting raw logs. If either boundary is missing or collection is incomplete, record the log result as **not verified**, even when no marker matched. Report storage and backup observations separately. An incomplete log result does not pass the full K02 check.

If you use targeted ADB to drive the stock API 26 file picker, switch drivers before staging the test key. End any Appium session and verify its forward is gone. In the picker drawer, select **Downloads**. Require one enabled, visible row with the exact filename of the staged test key. Tap it once and confirm the ordinary app displays the expected key label before saving. Stop if the row is absent or ambiguous.

Use the Android SDK `default;x86_64` images for API 26 (revision 1) and API 36 (revision 2). Record the actual image's SDK package, revision, `system.img` SHA-256, and guest fingerprint. Select LocalTransport with `bmgr transport`. Check that `bmgr list transports` marks it as active. Use `android/com.android.internal.backup.LocalTransport` on API 26 and `com.android.localtransport/.LocalTransport` on API 36. Do not use a cloud transport.

Use the synthetic backup fixture as an independent control. Select the emulator serial explicitly. Generate one random 32-character lowercase hex nonce and use it for all three fixture phases. In the command below, replace `PHASE` with `seed`, `fresh`, or `verify`.

```sh
adb -s "$serial" shell am instrument -w -r -e phase PHASE -e nonce "$nonce" \
    jp.ydog.kelpi.k02backup/.BackupFixture
```

1. Enable Backup Manager with `bmgr enable true`. Verify `bmgr enabled` reports it enabled. Install the fixture and require `SEED_PASS` from the `seed` phase. Run `bmgr backupnow jp.ydog.kelpi.k02backup` and confirm success. Record the single `Local disk image` restore set from `bmgr list sets`.
2. Disable auto-restore. Confirm `dumpsys backup` reports it disabled before reinstalling either package. Uninstall and reinstall the fixture. Require `FRESH_PASS` from the `fresh` phase before restoring the fixture with `bmgr restore TOKEN jp.ydog.kelpi.k02backup`.
3. Require a successful one-package restore and `RESTORE_PASS` from the `verify` phase. The fixture verifies that the positive `filesDir` canary returns and that the `noBackupFilesDir` canary and stored profile stay absent. Require a successful instrumentation result for each phase. A failed or missing positive control cannot prove exclusion.
4. For the ordinary APK, confirm that Backup Manager refuses the package's backup request. Verify auto-restore is still off. Uninstall the ordinary app without keeping its data and reinstall the exact APK. Confirm the saved profile and credential are absent in the app and in the scoped storage check. Explicitly restore the ordinary package from the same LocalTransport restore set that passed the fixture control. Require a successful restore of zero packages. Repeat the app and storage checks to confirm the profile and credential are still absent.

### Cleanup and evidence

Keep a reproducible sanitized transcript with the tools and versions, artifact hashes, device provenance, expected boundary, commands or UI actions, expected and observed results, and pass or fail for each step. Record setup, product checks, failures, unverified steps, and cleanup separately. Retain only sanitized verdicts, not raw captures, app files, device logs, or secret material. Remove only resources owned by the run, including the Appium session and its forward, staged inputs, installed test packages, and emulator. Verify cleanup and discard the guest and inputs. Do not reuse a failed guest.

The guarded fixture commands and results below are historical. The custom `guard.sh` is not required for this procedure and does not prove that this procedure's controls were met. The recorded API 36 results do not establish current ordinary APK storage behavior on either API.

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

## Historical private lease for the API 36 fixture commands

The following describes the historical guarded runner, not a requirement for the current procedure. If rerunning that runner, do not boot an emulator or run ADB until the operator expressly grants a private lease. Use only a disposable API 36 emulator, a dedicated private ADB server, and a network namespace containing only loopback. Do not add a cloud account or use a production or physical device. Start the leased emulator and its private ADB server in that namespace. Identify their actual process IDs from the launch, not unrelated processes. Keep other processes out of the namespace throughout the run.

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
