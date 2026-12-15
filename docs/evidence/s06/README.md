# Launch the one-host Android prototype

Use a private emulator and a disposable SSH host. Do not provision a personal key or a production host. The prototype starts with one developer-provisioned endpoint. It has no setup screen and does not read configuration from launch intents.

## Build and install

1. Publish [the pinned herdr-kt SDK](../../../AGENTS.md#set-up-and-run) and [the pinned terminal renderer](../s04-view/README.md#build-the-renderer-once).
2. Build with JDK 17 and Android SDK 36. The renderer publication is the only step that needs an NDK.

	```sh
	./gradlew -PkelpiS06=true :app:assembleS06
	```

3. Start an API 36 x86-64 emulator on a private ADB server. Check that the server lists only your emulator. Set `ADB_PORT` to that server's port, other than `5037`, and `SERIAL` to the emulator serial. Install the dedicated APK.

	```sh
	device() { adb -P "$ADB_PORT" -s "$SERIAL" "$@"; }
	device install app/build/outputs/apk/s06/app-s06.apk
	```

## Provision the disposable host

To run Core and Pi on the emulator's host machine, start the fixture in another terminal. It needs `hc` 0.1.23, the [pinned Pi executable](../s02/probe.py), Python 3.11 or later, `sshd`, and `ssh-keygen`. It starts two interactive Pi sessions and attaches a separate read-only Core client. It does not control Android.

```sh
HOST_DIR=$(mktemp -d)
printf 'Host metadata: %s\n' "$HOST_DIR/host.json"
PYTHONDONTWRITEBYTECODE=1 python3 docs/evidence/s06/serve.py > "$HOST_DIR/host.json"
```

Read the JSON from your private terminal. Set `HOST=10.0.2.2` for the standard Android emulator's host address. Set `PORT`, `USER_NAME`, `HOST_KEY`, `CLIENT_KEY`, and `STRUCTURED_TERMINAL` from `port`, `user`, `hostKey`, `clientKey`, and `structuredTerminal`. `HOST_KEY` is the base64 public key blob, not a fingerprint. The fixture binds to `127.0.0.1` and accepts only its fresh RSA test key. Keep the fixture running until cleanup.

For a separate disposable host, use its reachable address. Restrict the test credential to `kelpi-s05-core` for the existing framed Core bridge and `kelpi-s05-pi` for the existing Pi bridge socket. Load the supported Pi extension before launching Kelpi. Leave `STRUCTURED_TERMINAL` empty to try terminal access only.

Stage the files using `run-as`. The APK does not contain either file.

```sh
pkg=jp.ydog.kelpi.s06
stage() {
	device exec-in run-as "$pkg" sh -c "mkdir -p files; umask 077; cat > files/$1"
}
stage s06-client-key < "$CLIENT_KEY"
printf 'host=%s\nport=%s\nuser=%s\nhostKey=%s\nstructuredTerminal=%s\n' \
	"$HOST" "$PORT" "$USER_NAME" "$HOST_KEY" "$STRUCTURED_TERMINAL" | stage s06.properties
```

To persist chat drafts, generate a UUID once for this disposable host profile and append `draftProfileId=<uuid>` to `s06.properties`. Reuse that same UUID after each restart. Do not derive it from the host address, name, process ID, or host key. A different UUID isolates drafts. Without this property, drafts remain in memory only. Drafts are limited to 65,536 characters. Chat shows storage errors and offers an explicit retry. Responses and tool history are not stored.

Writes are asynchronous. The editor does not acknowledge when a write commits, so it cannot guarantee recovery if the process dies before commit. Disconnect leaves the activity's draft writer running. Closing or recreating the activity cancels the writer's coroutine, but queued writes can still execute and an in-flight database operation can still finish. K03 should define writer ownership and the save acknowledgment for the production connection flow.

For a restart check, enter a draft, allow time for the asynchronous write, force-stop and reopen the app, then select the same Pi session. Verify that its draft returns, that another profile UUID does not expose it, and that accepted sends clear only the unchanged submitted draft. Verify rejected and unconfirmed sends retain it. This check requires the original Pi session ID to remain stable. See the [S07 hidden chat regression](../s07/README.md#check-draft-clearing-while-chat-is-hidden) for the lost acknowledgement case.

## Check launcher and host-key verification

1. With a fresh fixture, stage its `wrongKey` value as `HOST_KEY` before the first launch. Open **Kelpi Prototype** in the Android launcher. Expect **Host key rejected** and no entries at the fixture's `commandLog` path.
2. Force-stop the prototype. Restage `s06.properties` with the original `hostKey` and reopen **Kelpi Prototype**. Expect the Core terminal IDs in `structuredTerminal` and `fallbackTerminal` to appear. Do not start an Android test runner.
3. Select the configured terminal to see the chat composer. Select the other terminal to see terminal-only access.

The prototype lists sessions when it connects. See the [recorded S06 launcher check](verification.md). Use the [S07 host fixture](../s07/README.md) to check repeated sends, recovery, and disconnect.

## Clean up

1. Uninstall the prototype with `device uninstall jp.ydog.kelpi.s06`. This removes the staged key and configuration.
2. Stop `serve.py` with Ctrl+C. It stops Core and SSH and removes the generated keys. Remove the scratch metadata file and directory.
3. Stop the emulator and the private ADB server you started for this run.
