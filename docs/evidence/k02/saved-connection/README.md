# Saved connection boundary probe

The [app-source overlay](production/README.md) records the saved-host behavior before the Maven Central migration. The original probe below uses an unpublished SDK commit.

This is evidence code, not app wiring. `SavedHostSsh` loads one authenticated `HostProfileStore` snapshot per open. It configures the saved endpoint and pin with `UnknownHostKeyPolicy.REJECT` and supplies fresh private-key bytes to the SDK. The SDK clears the callback array. `HostProfile` and the SSH implementation can retain other copies, so this is not a guarantee that every memory copy is wiped. The caller must establish trust before saving a profile.

The build archives unpublished herdr-kt commit `90bac349bc95746df337260f455c619e88978e26`, publishes it into a temporary Maven repository, and builds the probe against its Android AAR. It compiles the real `HostProfileStore.kt`. It does not change `.herdr-maven`, the production SDK pin, or the launcher. The snapshot version alone does not identify the SDK source.

The runner reuses the A02 fixture, converts its synthetic RSA client key to PKCS#8, and adds a command counter to its forced-command wrapper before connecting. It generates a fresh profile ID. It saves the profile, force-stops the app, calls `terminal.list` after reopening it, then force-stops it and rotates the host key on the same loopback endpoint. It requires changed-key rejection and verifies that the rotated host did not execute a command. It scans logcat and probe app data for synthetic private-key material. The fixture keeps synthetic keys on the local host until cleanup. The scan is not a backup test or proof that no other copies exist.

## Run

Accept the Android SDK license first. Install JDK 17, Android SDK 36, build-tools 36, an API 36 Google APIs x86-64 image, Python 3, OpenSSH, and `hc` 0.1.23. The fixture uses a disposable local Core session and loopback-only SSH. Use no real credentials.

```sh
export JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/android-sdk
export PATH="$ANDROID_HOME/platform-tools:$PATH"
export K02_WORK=$(mktemp -d /tmp/kelpi-k02-saved.XXXXXXXX)
mkdir -p "$K02_WORK"/{avd,user,home,out}
chmod 700 "$K02_WORK"
docs/evidence/k02/saved-connection/build.sh /path/to/herdr-kt "$K02_WORK/out"
printf 'no\n' | HOME="$K02_WORK/home" ANDROID_USER_HOME="$K02_WORK/user" \
  ANDROID_AVD_HOME="$K02_WORK/avd" "$ANDROID_HOME/cmdline-tools/23.0/bin/avdmanager" \
  create avd -n k02saved -k 'system-images;android-36;google_apis;x86_64'
docs/evidence/k02/saved-connection/emulator-shell.sh python3 \
  docs/evidence/k02/saved-connection/run.py emulator-22570 "$K02_WORK/out/k02-probe-debug.apk"
```

If the downloaded AAPT2 cannot execute, set `AAPT2_OVERRIDE` to the SDK build-tools `aapt2`. The wrapper fails closed if `ss` is unavailable or fails, refuses occupied ports 22568, 22570, and 22571, and starts a foreground child ADB server with a dummy `--one-device` filter. It checks the listener belongs to that child and that the server sees only the emulator. It terminates its own emulator and server processes on exit, not an ADB server selected by port. Port inspection and binding are not atomic; the ownership check rejects a competing listener. Fixture startup, rotation, and ADB operations have time limits. The runner removes its reverse mappings, uninstalls the probe, and stops the fixture. Check for leftover processes after interruption before removing the scratch directory.

Run `python3 docs/evidence/k02/saved-connection/test-wrapper.py` to check that missing or failing port inspection exits without invoking ADB.

## Result and limits

The wrapper fix was checked with that test, `bash -n`, and Python syntax parsing. It was not rerun on an emulator after the fix. No APK was built for the fix, so there is no new APK digest.

The original probe report recorded a run on an API 36 x86-64 private emulator built from unpublished herdr-kt commit `90bac349bc95746df337260f455c619e88978e26`. Its APK digest was not recorded, so the exact APK cannot be independently identified. That pre-wrapper-fix run reported `K02_SAVE_PASS`, `K02_TRUSTED_PASS`, `K02_CHANGED_PASS`, and `K02_LOG_AND_APP_DATA_SCAN_PASS`. The trusted command log was nonempty and did not change during rejection. That historical result does not verify the revised wrapper or reused fixture. The run does not establish API 26, physical-device, shipping AAR, backup, or production integration behavior, and does not mark K02 complete. K01 owns key generation and import. K03 owns setup UI and production wiring. D01 is separate.
