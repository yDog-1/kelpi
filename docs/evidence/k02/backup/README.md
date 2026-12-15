# K02 backup fixture

This isolated debug APK compiles the actual `HostProfileStore` source. Its synthetic package `jp.ydog.kelpi.k02backup` enables Android backup; it does not change Kelpi's app or backup settings. `seed` writes a positive `filesDir` canary, a negative `noBackupFilesDir` canary, and a synthetic profile through the store. `verify` requires the positive canary to have returned and both negative controls to be absent. A missing positive is a failure, not proof of exclusion. The fixture makes no claim about restoring Keystore keys or the production app.

## Offline build

From the repository root, with the local JDK and validated SDK available:

```sh
export JAVA_HOME=/nix/store/3wjagmg92qd8i4sn8qqgv74781iwgag7-openjdk-17.0.21.1+2
export ANDROID_HOME=/tmp/kelpi-s04-sdk-no-ndk-499710
./gradlew --offline --project-dir docs/evidence/k02/backup :assembleDebug \
  -Pandroid.aapt2FromMavenOverride="$ANDROID_HOME/build-tools/36.0.0/aapt2"
sha256sum docs/evidence/k02/backup/build/outputs/apk/debug/kelpi-k02-backup-debug.apk
```

The staged APK is in the ignored build directory, not versioned. Inspect the APK's package and merged manifest before use. The historical run used the APK with SHA-256 `c0769cbed928665d5b449047046a607ba8fb45ccaf571e340515fffc21f4f7b2`; the current fixture has changed and must be rebuilt.

## Private lease required before any device work

Do not boot an emulator or run ADB until the operator expressly grants a private lease. Use only a disposable API 36 emulator, a dedicated private ADB server, and a network namespace containing only loopback. Do not add a cloud account or use a production or physical device. Start the leased emulator and its private ADB server in that namespace. Identify their actual process IDs from the launch, not unrelated processes. Keep other processes out of the namespace throughout the run.

Run the same fixture runner inside that namespace after the emulator is ready:

```sh
export PATH="$ANDROID_HOME/platform-tools:$PATH"
export K02_ADB_SERVER_PORT=<private-port-not-5037>
export ANDROID_SERIAL=emulator-<console-port>
export K02_EMULATOR_PID=<emulator-process-pid>
export K02_ADB_SERVER_PID=<adb-server-process-pid>
docs/evidence/k02/backup/run.sh docs/evidence/k02/backup/build/outputs/apk/debug/kelpi-k02-backup-debug.apk
```

The guard requires `/proc/1/ns/net` to be readable and different from the runner's namespace. Some unprivileged `unshare -Urn` environments deny that read; the guard fails closed there. Use an isolated launch that permits the check, and do not bypass it. This revision has not verified another launch method on an emulator.

The guard checks the namespace, the ADB server listener and device list, the target's emulator property, and the selected `com.android.localtransport/.LocalTransport`. It does not select a transport. The supplied emulator PID is checked for namespace membership, not bound to the selected serial. The lease owner must establish that the PID belongs to the selected emulator. The runner checks the guard before global backup-manager operations and package backup and restore requests. A private ADB port alone does not provide network isolation or prevent another process with namespace access from connecting between checks.

The runner inspects the APK package using `ANDROID_HOME/build-tools/36.0.0/aapt` before contacting the device. It requires the package-manager query to return empty output, and refuses an installed fixture or any unexpected output. The hermetic test models a missing package as empty output; that response has not been independently verified on a device in this revision. An unconfirmed install can leave data on the leased AVD. The runner reports that possibility and does not claim cleanup ownership. It disables auto-restore, checks that app data is empty after reinstall, and requires the restore to return a fresh per-run positive canary while excluding both negative controls. It requires package and overall backup success and an exact successful restore status. The runner attempts to uninstall the fixture it installed. It reports a cleanup failure or a skipped cleanup if the guard fails, and preserves an earlier failure status. Preserve its output as evidence. A failure, including a missing positive control, is not proof of exclusion. The runner changes backup settings on the disposable emulator. The lease owner remains responsible for those settings, the emulator, and the ADB server.

Run the hermetic fault tests without an emulator:

```sh
python3 -m unittest discover -s docs/evidence/k02/backup -p 'test_*.py'
```

## API 36 result

The [run log](api36-localtransport.log) reports a positive `filesDir` canary and absent `noBackupFilesDir` canary and profile after an explicit LocalTransport restore. Auto-restore was disabled before uninstall and reinstall. The [historical run script](api36-run.sh.txt) records the commands used, not a reusable runner. Its guard can accept failed or empty namespace queries, and its result checks and cleanup do not meet the stricter requirements for a rerun. The recorded result is therefore not conclusive evidence of backup exclusion. The log says cleanup ran, but does not establish successful cleanup.

This result applies to the synthetic package and this emulator only. It does not prove backup behavior on other Android versions or devices, or for the final app manifest. It does not establish Keystore key restoration or complete K02.
