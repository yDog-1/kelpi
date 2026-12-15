# Rerun the Android-generated encrypted key handshake

This sibling of the [encrypted KeyFiles probe](../encrypted/README.md) generates an RSA key on Android and encrypts its PKCS#8 private key with Bouncy Castle. The host authorizes the generated public key in the existing A02 SSH fixture. The pinned SDK reads the encrypted file through `SshCredentials.KeyFiles` and calls `terminal.list`.

The original scratch run on an API 36 x86-64 emulator reported `A02_TRUSTED_PASS`, instrumentation code `-1`, and one fixture forced command. The scratch runner checked those results. The overlay below packages that scratch; it has not itself been replayed. It does not establish wrong-passphrase or changed-host-key behavior for an Android-generated key. It does not test API 26, a physical device, production credential storage, process death, or the K02 store. The passphrase is held in process memory as a string, and the probe deletes the private file on normal completion or caught failure, not necessarily after process death.

## Prepare

Use the prerequisites and pinned SDK publication procedure in the [encrypted probe](../encrypted/README.md#prepare). Run from the Kelpi repository root. Use a private scratch directory and do not share it. It contains synthetic private key material and fixture data.

```sh
export JAVA_HOME=/path/to/jdk-17 ANDROID_HOME=/path/to/android-sdk
export ANDROID_SDK_ROOT="$ANDROID_HOME"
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

The wrapper uses private ports 22268, 22270, and 22271. It refuses to start if they are occupied. The runner uses reverse port 32170 inside that private ADB server.

```sh
bash "$work/emulator-shell.sh" bash "$work/run.sh"
```

Require exit status zero, `A02_TRUSTED_PASS`, instrumentation code `-1`, and the one forced command message. The runner starts and stops the fixture, removes its reverse mapping, and uninstalls the probe. The wrapper stops its emulator and private ADB server. If interrupted, check for remaining fixture and emulator processes before removing the private scratch directory.
