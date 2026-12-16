# Rerun the encrypted KeyFiles handshake

This probe extends the [A02 consumer](../../a02/README.md) without changing the app or SDK. The host wraps a synthetic RSA fixture key as encrypted PKCS#8. Android loads that file through the pinned SDK's `SshCredentials.KeyFiles` passphrase callback. The trusted phase checks `terminal.list`. The wrong-passphrase phase must fail authentication. The changed-host-key phase retains the original pin after the fixture rotates its host key at the same endpoint.

The API 36 x86-64 emulator run returned `A02_TRUSTED_PASS`, `A02_WRONG_PASS`, and `A02_CHANGED_PASS`, each with instrumentation code `-1`. The fixture recorded one forced command for the trusted phase and zero for each rejection. The passphrase is synthetic and passed as an instrumentation argument. This is not production passphrase provisioning, Android-side key encryption, persistent credential storage, or API 26 evidence.

## Prepare

Accept the Android SDK license. Install JDK 17, SDK 36, build-tools 36, an API 36 Google APIs x86-64 system image, emulator, `patch`, OpenSSL, and the [A02 fixture dependencies](../../a02/README.md#fixture-and-device-procedure). Publish and validate the pinned SDK using `scripts/publish-herdr-kt.sh /path/to/herdr-kt` in the repository whose `.herdr-maven` you use. The recorded runs used unpatched herdr-kt. To reproduce that SDK, publish from an unpatched Kelpi checkout. On a checkout with an SDK patch, the same consumer commands exercise the patched SDK instead. Record the patch digest printed by the publisher with new results. Do not substitute a snapshot version for the receipt. Stop concurrent publishers and builds if validation fails, as described in `AGENTS.md`.

Run from the Kelpi repository root. Use a fresh private scratch directory. The directory contains synthetic private keys and a passphrase. Do not commit or share it.

```sh
export JAVA_HOME=/path/to/jdk-17 ANDROID_HOME=/path/to/android-sdk
export ANDROID_SDK_ROOT="$ANDROID_HOME"
scripts/publish-herdr-kt.sh --check
repo=$(realpath .herdr-maven)
work=$(mktemp -d /tmp/kelpi-k02-encrypted.XXXXXXXX)
chmod 700 "$work"
cp docs/evidence/k02/encrypted/*.sh "$work/"
cp -R docs/evidence/a02/consumer "$work/consumer"
patch -d "$work/consumer" -p1 < docs/evidence/k02/encrypted/consumer.patch
mkdir -p "$work/home" "$work/user" "$work/avd"
export ANDROID_USER_HOME="$work/user" ANDROID_AVD_HOME="$work/avd"
./gradlew -p "$work/consumer" --no-daemon \
  -PprobeRepository="$repo" verifyAndroidArtifact assembleDebug
printf 'no\n' | HOME="$work/home" "$ANDROID_HOME/cmdline-tools/23.0/bin/avdmanager" \
  create avd -n k02encrypted -k 'system-images;android-36;google_apis;x86_64'
```

If the downloaded AAPT2 cannot execute on the host, add `-Pandroid.aapt2FromMavenOverride="$ANDROID_HOME/build-tools/36.0.0/aapt2"` to the Gradle command. Set `OPENSSL` to an OpenSSL executable if it is not on `PATH`.

## Run

The emulator wrapper refuses occupied private ports 21968, 21970, and 21971. It starts a private ADB server and checks that the only attached device is `emulator-21970`. Do not run another probe against these ports at the same time.

```sh
bash "$work/start-fixture.sh"
bash "$work/emulator-shell.sh" bash "$work/run.sh"
```

Require exit status zero and all three results above. The runner checks the encrypted file's device-side hash, the command counts, the rotated endpoint, and removal of the staged key after each phase. The emulator wrapper stops its emulator and private ADB server. The runner removes its reverse mapping, uninstalls the probe, and stops the fixture. If launch fails before the runner starts, stop the fixture identified in `"$work/fixture.pid"` after verifying that it is still the fixture process. If interrupted, verify that the emulator, private ADB server, fixture, and test app have stopped. Remove the private scratch directory after inspection.
