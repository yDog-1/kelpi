# Run the K01 Android key probe

This probe copies the app's `SshKey.kt` into the A02 test consumer. Android calls `SshKey.generate()` and `SshKey.import()` in separate instrumentation runs. The import input is a synthetic RSA key generated independently with Android JCA. The probe encrypts each returned private key in memory with Bouncy Castle before writing it to the app's private files. It keeps the random passphrase in process memory and never adds it to an instrumentation argument or file. The host validates each public line with `ssh-keygen` and authorizes it in the disposable SSH fixture. The pinned SDK authenticates and checks the `terminal.list` response.

The copied `SshKey.kt` now uses an explicit Bouncy Castle provider for PKCS#8 decoding. The overlay uses the same Bouncy Castle 1.87 versions as the app. The herdr-kt pin is unchanged.

The original API 36 x86-64 emulator run used Bouncy Castle 1.79 for encryption and Android's default provider for decoding. It passed both paths. Each returned `A02_TRUSTED_PASS` and instrumentation code `-1`. The fixture recorded one forced command per path. This does not establish API 26 or physical-device behavior, production storage, process-death cleanup, or encrypted import support. The probe deletes its encrypted private file on normal completion and caught failure. The test uses synthetic keys only.

## Prepare

Use the prerequisites and pinned SDK publication procedure in the [K02 encrypted probe](../../k02/encrypted/README.md#prepare). Run from the repository root. Use a private scratch directory. Do not share it.

```sh
export JAVA_HOME=/path/to/jdk-17 ANDROID_HOME=/path/to/android-sdk
export ANDROID_SDK_ROOT="$ANDROID_HOME"
scripts/publish-herdr-kt.sh --check
repo=$(realpath .herdr-maven)
work=$(mktemp -d /tmp/kelpi-k01-android.XXXXXXXX)
chmod 700 "$work"
cp docs/evidence/k01/android/*.sh "$work/"
cp -R docs/evidence/a02/consumer "$work/consumer"
patch -d "$work/consumer" -p1 < docs/evidence/k01/android/consumer.patch
mkdir -p "$work/consumer/src/main/java/jp/ydog/kelpi/keys" "$work/home" "$work/user" "$work/avd"
cp app/src/main/java/jp/ydog/kelpi/keys/SshKey.kt "$work/consumer/src/main/java/jp/ydog/kelpi/keys/"
export ANDROID_USER_HOME="$work/user" ANDROID_AVD_HOME="$work/avd"
./gradlew -p "$work/consumer" --no-daemon -PprobeRepository="$repo" verifyAndroidArtifact assembleDebug
printf 'no\n' | HOME="$work/home" "$ANDROID_HOME/cmdline-tools/23.0/bin/avdmanager" \
  create avd -n probe -k 'system-images;android-36;google_apis;x86_64'
```

If AAPT2 cannot execute on the host, use the override described in the encrypted probe. The fixture also needs its documented dependencies and `ssh-keygen`.

## Run

The wrapper refuses occupied ports 22468, 22470, and 22471. It starts a private ADB server with a dummy `--one-device` selector and checks that the emulator is the only attached device. Do not run another probe on these ports.

```sh
bash "$work/emulator-shell.sh" bash "$work/run.sh"
```

Require exit status zero and a success line for both sources. The runner checks each public line, the SDK result, and the fixture command count. It removes the reverse mapping, uninstalls the probe, and stops the fixture. The wrapper stops the emulator and private ADB server. After an interruption, check for remaining processes before removing the scratch directory.
