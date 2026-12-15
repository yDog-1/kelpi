# A03: two SSH sessions on Android

This is a partial A03 result, not a background-connectivity guarantee. A disposable Android instrumentation app opens two herdr-kt SSH transports to two isolated A02 fixtures. It checks each original session with `terminal.list` in the foreground, after Home pauses the activity, and after the screen turns off. It then interrupts endpoint 1, checks that its original session fails and endpoint 2's original session still works, restores endpoint 1, and opens a fresh transport and session to it. The two fixtures use separate SSH servers, host keys, Core processes, and test keys. Their terminal addresses can be equal because they belong to separate Core processes.

## Reproduce

Accept the Android SDK license before using the SDK. Use a private emulator and ADB server. The runner accepts emulator serials only. It uses `10.0.2.2` to reach the host's loopback-only fixture servers, so it is not a physical-device procedure. It installs and uninstalls `jp.ydog.kelpi.a03` on the selected emulator. Do not use production credentials or a shared emulator.

Install `hc` 0.1.23, `sshd`, `ssh-keygen`, Python 3, and `adb`. Set `ANDROID_HOME` to SDK 36 and `JAVA_HOME` to JDK 17. Provide a private ADB server port and start a private emulator on that server. Build with a local herdr-kt repository containing the A01 pin:

```sh
docs/evidence/a03/build.sh /path/to/herdr-kt /tmp/a03-apk
ANDROID_ADB_SERVER_PORT=50398 python3 docs/evidence/a03/run.py emulator-5576 /tmp/a03-apk/a03-probe-debug.apk normal
ANDROID_ADB_SERVER_PORT=50398 python3 docs/evidence/a03/run.py emulator-5576 /tmp/a03-apk/a03-probe-debug.apk no-cut
ANDROID_ADB_SERVER_PORT=50398 python3 docs/evidence/a03/run.py emulator-5576 /tmp/a03-apk/a03-probe-debug.apk no-restore
```

The `normal` run must pass. The runner checks the ordered instrumentation stages and proxy events for each mode. The `no-cut` control must fail because the original connection still works. The `no-restore` control must reach the fresh connection attempt, witness its rejection in the proxy, and report an SSH connection failure caused by a reset or a closed connection. The normal cut must shut down at least one active proxy connection; the original request must report a closed session or ended transport in its error chain. The instrumentation output includes that error. Other outcomes fail the runner.

A loopback-only proxy forwards endpoint 1. Its separate loopback control socket shuts down established proxy connections and rejects new ones on `cut`, then allows new connections on `restore`. Endpoint 2 bypasses this proxy. Both sockets are reachable by the emulator through `10.0.2.2`; do not run this controller on an untrusted host. Run `python3 docs/evidence/a03/test_proxy.py -v` to check cut, rejection, and cleanup with an idle controller client and an active proxy connection. Run `python3 docs/evidence/a03/test_cleanup.py -v` to check cleanup failure reporting.

If the downloaded AAPT2 cannot execute, set `AAPT2_OVERRIDE` to the SDK's `build-tools/36.0.0/aapt2`. The build publishes commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44` to a temporary Maven repository and verifies Android AAR selection. The runner starts two copies of the A02 fixture, stages synthetic keys in the app's private storage, and removes the app and fixtures when it exits. A forced kill can bypass cleanup. In that case, uninstall the app and stop the fixture processes. Do not publish fixture JSON or private key files.

## Observed original-session run

On 2026-12-15, an x86-64 Android 16 API 36 emulator used emulator 37.3.9 and a private ADB server. Battery saver was off. Device idle reported light and deep idle disabled, and forced idle off. The probe waited three seconds after Home and three seconds after screen off. It checked that the activity paused and that `PowerManager.isInteractive` was false before the respective requests.

```text
foreground: both original sessions returned their terminals
home: both original sessions returned their terminals
screen_off: both original sessions returned their terminals
A03_ORIGINAL_SESSIONS_PASS
INSTRUMENTATION_CODE: -1
```

The result shows that both original SSH-backed sessions responded at these checkpoints. It does not show uninterrupted connectivity between checkpoints or behavior under Doze, extended background time, physical-device power management, real network loss, explicit user exit, or reboot. Instrumentation keeps the test process active and is not a production background service. These remaining scenarios are required before A03 is complete. The probe closes its sessions after the checks, but this is not a test of the product's explicit-exit behavior.

## Observed controlled interruption

On 2026-12-15, a newly created x86-64 Android 16 API 36 emulator used private ADB server port 56323 and emulator ports 5684 and 5685. Process ownership was checked after startup. The probe used the same synthetic fixture design and waited three seconds at each background checkpoint. Battery saver and device idle settings were not recorded for this run.

```text
normal: proxy cut:1; original endpoint 1 failed; original endpoint 2 succeeded
normal: fresh endpoint 1 succeeded; A03_RECOVERY_PASS
normal: PROXY_EVENTS: ['cut shutdown=1', 'restore allowed=True']
no-cut: original endpoint 1 unexpectedly succeeded
no-cut: PROXY_EVENTS: ['cut skipped']
no-restore: fresh endpoint 1 SSH connection failed
no-restore: PROXY_EVENTS: ['cut shutdown=1', 'restore allowed=False', 'rejected']
```

Each control exited successfully only after the runner saw its expected instrumentation stages and proxy events. The original-session failure is logged with its stack trace; its exact cause can vary with timing. This is a synthetic TCP interruption, not an Android network transition. Recovery uses a new SSH transport and a new session, not automatic reconnection or recovery of the original session. The test runs under instrumentation and has not been repeated on a physical device. It does not establish production background survival, real-device power management, or explicit user exit. Closing the instrumentation sessions and uninstalling its app are test cleanup, not production exit.
