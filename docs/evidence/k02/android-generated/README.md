# Rerun the Android-generated encrypted key handshake

This sibling of the [encrypted KeyFiles probe](../encrypted/README.md) generates an RSA key on Android and encrypts its PKCS#8 private key with Bouncy Castle. The host authorizes the generated public key in the existing A02 SSH fixture. The pinned SDK reads the encrypted file through `SshCredentials.KeyFiles` and calls `terminal.list`.

An independent run of the packaged overlay on an API 36 x86-64 emulator reported `A02_TRUSTED_PASS`, instrumentation code `-1`, and one fixture forced command. The runner verified that `terminal.list` returned the fixture terminal. This does not establish wrong-passphrase or changed-host-key behavior for an Android-generated key. It does not test a physical device, production credential storage, process death, or the K02 store. The passphrase is held in process memory as a string, and the probe deletes the private file on normal completion or caught failure, not necessarily after process death.

## Prepare

Use the prerequisites and pinned SDK publication procedure in the [encrypted probe](../encrypted/README.md#prepare). Run from the Kelpi repository root. Use a fresh private scratch directory for each run and do not share it. It contains synthetic private key material and fixture data.

```sh
export JAVA_HOME=/path/to/jdk-17 ANDROID_HOME=/path/to/android-sdk
export ANDROID_SDK_ROOT="$ANDROID_HOME"
scripts/publish-herdr-kt.sh --check
repo=$(realpath .herdr-maven)
work=$(mktemp -d /tmp/kelpi-k02-androidgen.XXXXXXXX)
chmod 700 "$work"
cp docs/evidence/k02/android-generated/*.sh "$work/"
cp -R docs/evidence/a02/consumer "$work/consumer"
patch -d "$work/consumer" -p1 < docs/evidence/k02/android-generated/consumer.patch
mkdir -p "$work/home" "$work/user" "$work/avd"
export ANDROID_USER_HOME="$work/user" ANDROID_AVD_HOME="$work/avd"
./gradlew -p "$work/consumer" --no-daemon \
  -PprobeRepository="$repo" verifyAndroidArtifact assembleDebug
printf 'no\n' | HOME="$work/home" "$ANDROID_HOME/cmdline-tools/23.0/bin/avdmanager" \
  create avd -n probe -k 'system-images;android-36;google_apis;x86_64'
```

If AAPT2 cannot execute on the host, use the override described in the encrypted probe. The A02 fixture also needs its documented dependencies and `ssh-keygen`.

## Run

The wrapper requires Linux `ss` with process information, `timeout`, and an ADB version that supports `--one-device` and `server nodaemon`. It uses private ports 22268, 22270, and 22271 and refuses to start if they are occupied or cannot be inspected. It waits for its own foreground ADB child to bind 127.0.0.1:22268 before starting the emulator or any ADB client. Run one wrapper at a time on these ports and use a separate scratch directory for each run. The runner uses reverse port 32170 inside the private ADB server.

```sh
bash "$work/emulator-shell.sh" bash "$work/run.sh"
```

Require exit status zero, `A02_TRUSTED_PASS`, instrumentation code `-1`, and the one forced command message. The runner starts and stops the fixture, removes its reverse mapping, and uninstalls the probe. The wrapper terminates only its own emulator and ADB child processes, escalating to `KILL` after five seconds. It does not call `adb kill-server`. If interrupted, check for remaining fixture and emulator processes before removing the private scratch directory.

## API 26

An independent run of revision `790abec` on Android 8.0.0 API 26 x86-64 returned `A02_TRUSTED_PASS`, instrumentation code `-1`, and one forced command. The image was build `OSR1.180418.004`, incremental `4931640`, `userdebug/test-keys`, with security patch `2018-04-05`. The run validated the pinned SDK publication and used a scratch consumer with `targetSdk = 26`. It did not change the production target SDK or inspect the generated manifest. This is not evidence that the current release APK supports API 26. Wrong passphrase, rotated host key, and authentication failure were not tested on API 26.

To rerun, follow Prepare with a fresh scratch directory. Before the Gradle command, change `targetSdk = 36` to `targetSdk = 26` in `"$work/consumer/build.gradle.kts"` only. Create the `probe` AVD with an API 26 x86-64 image instead of the API 36 image. Then follow Run. The observed run used private ADB port 22668 and emulator ports 22670 and 22671; the packaged wrapper uses its default private ports instead.

The runner checks the `ssh-rsa ` prefix while polling for `client.pub`. On API 26, `adb exec-out` returned success with a missing-file error as output, so exit status or nonempty output alone is insufficient. The marker command runs its redirection inside the app's `run-as` shell. A fresh scratch directory prevents stale fixture output from racing the new fixture.
