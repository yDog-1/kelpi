# A03: two SSH sessions on Android

This is a partial A03 result, not a background-connectivity guarantee. A disposable Android instrumentation app opens two herdr-kt SSH transports to two isolated A02 fixtures. It checks each original session with `terminal.list` in the foreground, after Home pauses the activity, and after the screen turns off. It does not open replacement transports between checks. The two fixtures use separate SSH servers, host keys, Core processes, and test keys. Their terminal addresses can be equal because they belong to separate Core processes.

## Reproduce

Accept the Android SDK license before using the SDK. Use a private emulator and ADB server. The runner accepts emulator serials only. It uses `10.0.2.2` to reach the host's loopback-only fixture servers, so it is not a physical-device procedure. It installs and uninstalls `jp.ydog.kelpi.a03` on the selected emulator. Do not use production credentials or a shared emulator.

Install `hc` 0.1.23, `sshd`, `ssh-keygen`, Python 3, and `adb`. Set `ANDROID_HOME` to SDK 36 and `JAVA_HOME` to JDK 17. Provide a private ADB server port and start a private emulator on that server. Build with a local herdr-kt repository containing the A01 pin:

```sh
docs/evidence/a03/build.sh /path/to/herdr-kt /tmp/a03-apk
ANDROID_ADB_SERVER_PORT=50398 python3 docs/evidence/a03/run.py emulator-5576 /tmp/a03-apk/a03-probe-debug.apk
```

If the downloaded AAPT2 cannot execute, set `AAPT2_OVERRIDE` to the SDK's `build-tools/36.0.0/aapt2`. The build publishes commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44` to a temporary Maven repository and verifies Android AAR selection. The runner starts two copies of the A02 fixture, stages synthetic keys in the app's private storage, and removes the app and fixtures when it exits. A forced kill can bypass cleanup. In that case, uninstall the app and stop the fixture processes. Do not publish fixture JSON or private key files.

## Observed run

On 2026-12-15, an x86-64 Android 16 API 36 emulator used emulator 37.3.9 and a private ADB server. Battery saver was off. Device idle reported light and deep idle disabled, and forced idle off. The probe waited three seconds after Home and three seconds after screen off. It checked that the activity paused and that `PowerManager.isInteractive` was false before the respective requests.

```text
foreground: both original sessions returned their terminals
home: both original sessions returned their terminals
screen_off: both original sessions returned their terminals
A03_ORIGINAL_SESSIONS_PASS
INSTRUMENTATION_CODE: -1
```

The result shows that both original SSH-backed sessions responded at these checkpoints. It does not show uninterrupted connectivity between checkpoints or behavior under Doze, extended background time, physical-device power management, network loss, recovery, explicit user exit, or reboot. Instrumentation keeps the test process active and is not a production background service. These remaining scenarios are required before A03 is complete. The probe closes its sessions after the checks, but this is not a test of the product's explicit-exit behavior.
