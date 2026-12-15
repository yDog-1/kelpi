# K02 storage failure probe

The probe builds the production `hoststorage` sources into `jp.ydog.kelpi.k02probe`. It uses Android Keystore and files in the probe app's sandbox. It does not build Kelpi or resolve herdr-kt. The probe deletes only its scratch directories and its own Keystore entry. It does not clear or uninstall any app.

## Run the probe

Use JDK 17, Android SDK 36 with build tools 36.0.0, and a disposable Android emulator. Start a private ADB server on an unused port. Start the emulator with the same ADB server port. For example, to use ADB port 5517 and emulator console port 5584, run:

```bash
adb -P 5517 start-server
ANDROID_ADB_SERVER_PORT=5517 ADB_SERVER_SOCKET=tcp:127.0.0.1:5517 \
  emulator -avd <disposable-avd> -port 5584 -no-snapshot
```

After the emulator boots, run this command from the repository root. The script rejects the default ADB port and physical device serials.

```bash
K02_ADB_SERVER_PORT=5517 ANDROID_SERIAL=emulator-5584 docs/evidence/k02/probe/run.sh
```

Pass `--offline` if the Gradle dependencies are cached. On NixOS, use the development shell's AAPT2 override or pass `-Pandroid.aapt2FromMavenOverride="$ANDROID_HOME/build-tools/36.0.0/aapt2"`.

## Results

On a private Android 16 API 36 emulator, the probe returned `3/11 passed` against candidate `d82519e`. Saving over tampered ciphertext and a blocked legacy rename both returned success instead of an error. With the storage fix, the same probe returned `11/11 passed` and `INSTRUMENTATION_CODE: -1`. The probe uses synthetic profile data and does not use the SDK.

## Storage states and limits

[Android 8's `AtomicFile`](https://android.googlesource.com/platform/frameworks/base/+/android-8.0.0_r1/core/java/android/util/AtomicFile.java) writes directly to the base path and uses `.bak` to protect an existing record. An interrupted first save can leave only a partial base file. The store cannot distinguish that file from a damaged committed record. It rejects the record and requires explicit deletion before reuse.

[Android 16's `AtomicFile`](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/util/AtomicFile.java) stages writes in `.new`. Its commit can log sync, close, and rename errors without throwing them. Its deletion does not report failures. The store now syncs and closes staging data before an atomic rename. It does not fall back to a non-atomic move. It ignores `.new` when loading and listing records, and authenticates the existing record before replacing it. A legacy `.bak` is authoritative. Once the replacement is staged, the store moves the authenticated `.bak` to the base path atomically before committing the replacement. A failure before the final rename leaves the prior committed record readable.

The lock coordinates threads in one app process only. If the process stops around the final rename before the caller sees a result, reload the record before retrying. The probe constructs interrupted file states without timing or process-kill races. It induces directory listing, read, staging, delete, and legacy rename failures, but does not inject sync or close failures. The store does not sync directory metadata, and the probe does not establish power-loss durability. It does not verify K02's SSH, SDK, backup, or device-restart requirements.
