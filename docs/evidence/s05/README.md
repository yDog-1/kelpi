# Replay the S05 Android app

Use only a disposable test host and a private Android emulator. The S05 build can connect only to Android loopback. It uses a fresh synthetic SSH key, a pinned host key, and two fixed remote commands. It has no host setup screen, saved profile, or release entry point.

## Build the opt-in APK

1. Publish the worktree's pinned herdr-kt SDK as described in [AGENTS.md](../../../AGENTS.md).
2. Publish the pinned renderer and notices as described in [S04's renderer instructions](../s04-view/README.md#build-the-renderer-once).
3. Build with JDK 17 and the Android SDK. An NDK is not required after the renderer is published.

```sh
./gradlew -PkelpiS05=true :app:assembleS05
```

The APK is `app/build/outputs/apk/s05/app-s05.apk`. `kelpiS05` is separate from `kelpiTerminal`. The S05 activity has no launcher intent and requires Android's `DUMP` permission. Ordinary debug and release do not include this activity or the terminal renderer.

## Drive the app

On Linux, use Python 3.11 or later, OpenSSH (`sshd` and `ssh-keygen`), and `hc` 0.1.23. The driver checks the Pi 1.10.0 executable at the pinned path in [S02's probe](../s02/probe.py).

1. Provision a fresh API 36 x86-64 AVD under a private `ANDROID_AVD_HOME`. Use a name starting with `s05`. Do not boot it yourself.
2. Start an isolated, empty ADB server on a free local port other than 5037. The operator who starts this server owns stopping it. Do not add any other device to it.
3. Run the driver with a free even emulator console port above the standard emulator discovery range. The example uses console port 20670 and emulator ADB port 20671. Pass the emulator executable or a wrapper that replaces itself with that executable, not a launcher that starts it in the background.

```sh
PYTHONDONTWRITEBYTECODE=1 python3 docs/evidence/s05/replay.py \
  --adb "$ANDROID_HOME/platform-tools/adb" --port 20668 \
  --emulator "$ANDROID_HOME/emulator/emulator" \
  --serial emulator-20670 --avd s05live \
  --apk app/build/outputs/apk/s05/app-s05.apk \
  --output /tmp/s05-replay
```

The driver holds an exclusive local lock for the ADB port and device from before preflight through shutdown. It starts and supervises a one-shot AVD with `-read-only -no-snapshot`. It stops that emulator on every exit after startup, including after an ambiguous ADB timeout. A timed-out install can still commit on the device. Do not reuse that device or try to clean it up by querying for the app. The driver discards the running instance instead. If the driver itself was killed, the operator must stop the remaining emulator before releasing the private runtime slot.

The driver installs the APK and starts the existing S02 bridge inside an interactive Pi, plus a second Pi without the bridge. It uses a local fake model and a private SSH server without forwarding or shell access. ADB reverse connects emulator loopback to that server. The driver stages a synthetic client key in the app's cache. It refuses an already-installed S05 package and only uninstalls after a successful install. It only removes a reverse rule after a successful `--no-rebind` command. It stops the fixture processes and writes screenshots and emulator logs to the new output directory.

The driver first tests a wrong host key, terminal-only fallback, a live structured response, and chat-to-terminal switching. It repeats the response and switch with another herdr client observing. In the last case the SSH helper drops the acknowledgment after Pi accepts the prompt. The driver checks the unknown-send message, rejects a mismatched status reply, and then recovers the original reply on a new connection. It checks one prompt on the wire, one matching custom message in Pi, and one model call. Add `--mode complete`, `--mode observer`, or `--mode lost-ack` to run only that case.

The [recorded run](replay.txt) covers the first S05 APK. See the Android [terminal view](complete-terminal.png), [unknown send](unknown-before-reconnect.png), and [recovered response](lost-ack-chat.png). The current driver also holds the initial send before it reaches Pi and checks that **Reconnect** is absent while sending and on the unconfigured session.

Run the cleanup regression tests without an emulator:

```sh
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s docs/evidence/s05 -p test_replay.py -v
```

## Fixture contract and limits

The launch intent supplies the loopback port, SSH user, pinned public host key, and optional Core address for the startup-configured Pi. It supplies no private key, host name, or command. The SSH server dispatches `kelpi-s05-core` to the existing Core and `kelpi-s05-pi` to the existing private S02 bridge socket. The app lists live Core targets and offers chat only when the configured target's Core PID matches the bridge identity. The S02 adapter checks PID, start ticks, session ID, and branch leaf before a write.

The replay exercises one structured run per Pi. **Reconnect** opens a fresh SSH helper and asks for the status of that run. It never resends the prompt. The separate Core connection can stay open during that recovery. This does not verify automatic Core reconnect after a full network outage, recovery after app or Pi restart, background operation, physical devices, or production credential storage.
