# A02: Android SSH foreground probe

**A02 passed on an emulator and a physical device.** This disposable Android consumer publishes the A01-pinned herdr-kt commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44` to a temporary Maven repository and verifies that the Android AAR is selected. The snapshot version is not the pin: the archived Git commit is. It uses A01's AGP 9.2.0, Kotlin/Compose compiler 2.4.21, JDK 17, SDK 36, and minSdk 26. The fixture and credentials are synthetic. Do not use a production SSH key or host.

The trusted phase pins a supplied SSH host key, authenticates with a test private key, connects to framed Core, and checks that `terminal.list` contains the expected live terminal address. After the server's host key is rotated at the **same endpoint**, the changed phase retains the original pin and requires `HostKeyRejected` with reason `CHANGED` and the expected new key fingerprint. The keys must be distinct and have the same algorithm. Separate invocations mean the operator must preserve the endpoint and original pin between phases; the probe does not persist trust. A successful run is not evidence of secure credential storage or lifecycle behavior.

## Build

Accept the Android SDK license independently. Supply a local Git repository containing the pin and an output directory outside the repository:

```sh
export ANDROID_HOME=/path/to/android-sdk JAVA_HOME=/path/to/jdk-17
# On hosts where downloaded AAPT2 cannot execute:
export AAPT2_OVERRIDE="$ANDROID_HOME/build-tools/36.0.0/aapt2"
docs/evidence/a02/build.sh /path/to/herdr-kt /tmp/a02-apk
```

The script uses the pinned SDK Gradle wrapper, publishes into a fresh temporary repository, assembles the consumer, copies `a02-probe-debug.apk` to the output directory and removes intermediate files. Network access may be required for dependencies.

## Fixture and device procedure

`python3 docs/evidence/a02/fixture.py` requires `hc` **0.1.23**, `sshd`, `ssh-keygen`, and a working local OpenSSH server configuration. It starts an isolated Core with a synthetic long-running terminal and an RSA key-only SSH server bound to `127.0.0.1`. It prints one JSON object containing `pid`, `port`, `user`, `clientKey`, `hostKey`, `changedHostKey`, `command`, and `terminal`. Keep it running. Its temporary directory contains private keys; do not publish it or logs containing credentials. It cleans up on SIGINT or SIGTERM. If forcibly killed, remove the printed key's parent directory and any remaining fixture processes yourself.

Use only your own explicitly selected device with `adb -s SERIAL`; do not run commands on another person's device. Use a private ADB server and confirm the serial before every device operation. Forward a device loopback port to the fixture's loopback port (works for a USB-connected physical device too):

```sh
adb -s SERIAL reverse tcp:DEVICE_PORT tcp:FIXTURE_PORT
adb -s SERIAL install -r /tmp/a02-apk/a02-probe-debug.apk
```

Set shell variables from the JSON: `PORT=DEVICE_PORT`, `USER_NAME=user`, `CLIENT_KEY=clientKey`, `ORIGINAL_HOST_KEY_BLOB=hostKey`, `NEW_HOST_KEY_BLOB=changedHostKey`, `COMMAND_PATH=command`, `TERMINAL_ADDRESS=terminal`. The key values are the base64 SSH public-key blobs, not fingerprints or whole public-key lines. If using an external fixture instead, it must offer a reachable SSH endpoint, a restricted test key, a single executable for framed `hc connect`, and a live terminal with a known address. Use the same RSA algorithm for both host keys.

Stage the private key and run the trusted phase:

```sh
adb -s SERIAL exec-in run-as jp.ydog.kelpi.a02 sh -c \
  'mkdir -p files; umask 077; cat > files/client_key' < "$CLIENT_KEY"
adb -s SERIAL shell am instrument -w -r \
  -e phase trusted -e host 127.0.0.1 -e port "$PORT" -e user "$USER_NAME" \
  -e hostKey "$ORIGINAL_HOST_KEY_BLOB" -e command "$COMMAND_PATH" \
  -e terminal "$TERMINAL_ADDRESS" jp.ydog.kelpi.a02/.ProbeInstrumentation
```

Require `A02_TRUSTED_PASS`. Rotate the fixture key with `kill -USR1 PID` and wait for its `hostKeyRotated` JSON event. Keep the same reverse mapping and original pin. Stage the client key again using the command above, then:

```sh
adb -s SERIAL shell am instrument -w -r \
  -e phase changed -e host 127.0.0.1 -e port "$PORT" -e user "$USER_NAME" \
  -e hostKey "$ORIGINAL_HOST_KEY_BLOB" -e changedHostKey "$NEW_HOST_KEY_BLOB" \
  -e command "$COMMAND_PATH" jp.ydog.kelpi.a02/.ProbeInstrumentation
```

Require `A02_CHANGED_PASS`; any other exception, a different presented key, or successful connection fails the phase. Each phase deletes its device-side private key on success or caught failure. A process kill can bypass cleanup: uninstall the probe after testing, and verify cleanup if interrupted. Remove the reverse mapping, stop the fixture, and remove the APK and local test artifacts. Do not paste key material into shared logs.

## Evidence boundary

On an x86-64 API 36 Google APIs emulator (Android 16, emulator 37.3.9), the A01 Nix SDK/JDK and AAPT2 override assembled the consumer and selected the pinned AAR. The checked-in fixture ran Core `hc 0.1.23` with a synthetic shell/sleep terminal, a loopback-only OpenSSH server, and freshly generated RSA test keys. A private ADB server and `adb reverse` connected the emulator to that fixture. No Pi or model was used.

```text
INSTRUMENTATION_RESULT: result=A02_TRUSTED_PASS
INSTRUMENTATION_CODE: -1
fixture host key rotated at same port
INSTRUMENTATION_RESULT: result=A02_CHANGED_PASS
INSTRUMENTATION_CODE: -1
```

The first phase obtained the fixture's live terminal address through `terminal.list`. The second required `CHANGED` for the replacement key while retaining the original pin. The test also passed against a separately prepared loopback fixture using the emulator's `10.0.2.2` host address.

On a USB-connected Samsung SCV45 running Android 12 (API 31), the pinned AAR consumer used `adb reverse` to reach the checked-in fixture. The trusted phase returned `A02_TRUSTED_PASS`. After the fixture rotated its host key on the same port, the changed phase returned `A02_CHANGED_PASS`. Both instrumentation runs returned code `-1`. The probe app and reverse mapping were removed after the run.

These results establish foreground SSH behavior for the tested setups. They do not establish background operation or secure credential storage.
