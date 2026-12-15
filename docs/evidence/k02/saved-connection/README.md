# Saved connection boundary probe

This is evidence code, not app wiring. `SavedHostSsh` loads one authenticated `HostProfileStore` snapshot per open. It configures the saved endpoint and pin with `UnknownHostKeyPolicy.REJECT` and supplies fresh private-key bytes to the SDK. The SDK clears the callback array. `HostProfile` and the SSH implementation can retain other copies, so this is not a guarantee that every memory copy is wiped. The caller must establish trust before saving a profile.

The build archives unpublished herdr-kt commit `90bac349bc95746df337260f455c619e88978e26`, publishes it into a temporary Maven repository, and builds the probe against its Android AAR. It compiles the real `HostProfileStore.kt`. It does not change `.herdr-maven`, the production SDK pin, or the launcher. The snapshot version alone does not identify the SDK source.

The runner generates a fresh profile ID and a synthetic RSA key. It saves the profile, force-stops the app, calls `terminal.list` after reopening it, then force-stops it and rotates the host key on the same loopback endpoint. It requires changed-key rejection and verifies that the rotated host did not execute a command. It scans logcat and probe app data for synthetic private-key material. The fixture keeps synthetic keys on the local host until cleanup. The scan is not a backup test or proof that no other copies exist.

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

If the downloaded AAPT2 cannot execute, set `AAPT2_OVERRIDE` to the SDK build-tools `aapt2`. The wrapper refuses occupied ports 22568, 22570, and 22571 and starts an ADB server with a dummy `--one-device` filter. It checks that its private server sees only the emulator. It stops that emulator and server on exit. The runner removes its reverse mappings, uninstalls the probe, and stops the fixture. Check for leftover processes after interruption before removing the scratch directory.

## Result and limits

On an API 36 x86-64 private emulator, this probe built from the pinned unpublished source and returned `K02_SAVE_PASS`, `K02_TRUSTED_PASS`, `K02_CHANGED_PASS`, and `K02_LOG_AND_APP_DATA_SCAN_PASS`. The trusted command log was nonempty and did not change during rejection. The run does not establish API 26, physical-device, shipping AAR, backup, or production integration behavior. K01 owns key generation and import. K03 owns setup UI and production wiring. D01 is separate.
