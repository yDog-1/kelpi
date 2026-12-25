# R01 operator acceptance recipe

This historical procedure uses the relay-based launcher. For current builds, follow the [SSH host setup](../../../host/README.md). The full historical walkthrough was not verified. [PR #69](https://github.com/yDog-1/kelpi/pull/69) reports an earlier ordinary-launcher walkthrough on API 26 and 36. [PR #78](https://github.com/yDog-1/kelpi/pull/78) reports a saved-SSH overlay replay with herdr-kt 0.1.1, not this walkthrough. Do not substitute the S07 SSH dispatcher for the installed R01 relay.

The [focused R01/K02 storage verification](../k02/backup/README.md#focused-r01k02-ordinary-apk-storage-verification) has a separate lease boundary. It does not replace or change the walkthrough below.

## Run boundary

Run separately on API 26 x86_64 and API 36 x86_64. Use a disposable host, emulator, dedicated test key, and a private ADB server. Do not use real credentials. Use the same ordinary APK a user launches, not the S06 APK, an instrumentation runner, or a test-only activity. Record the app commit, APK SHA-256, package name and version, launcher component, Android image and build, ABI, host OS, Core, Pi, OpenSSH, Python, and relay versions for each run.

Follow [Run the persistent R01 host fixture](persistent-host.md) to start `serve.py run`, set `ROOT`, and attach a second Core client. The fixture runs the installed relay with a private Core socket, two real Pi terminals, a synthetic model, and an RSA SSH endpoint. Its wrapper records requests and command lifecycle, holds the first model fragment, and can drop one forwarded `accepted` record. Use the documented controls and verify the drop receipt. Record the fixture revision and keep its logs private. Do not point `hc` at a default socket. The host smoke check is not an Android acceptance run.

Before each run, create a private ADB server on a port other than 5037 and start one private emulator. Confirm the server lists only that emulator. Set `ADB_PORT` and `SERIAL`, and use the S06 convention for every device command:

```sh
	device() { adb -P "$ADB_PORT" -s "$SERIAL" "$@"; }
	device devices
	device shell getprop ro.build.version.sdk
	device shell getprop ro.product.cpu.abi
```

Set `APK`, `PKG`, and `COMPONENT` to the built ordinary APK, its package, and its resolved MainActivity launcher component. Run the [APK inspection](APK-CHECK.md) with `python3 -B docs/evidence/r01/check-apk.py --aapt2 "$ANDROID_HOME/build-tools/36.0.0/aapt2" "$APK"`. Add `--release` for a release APK, `--renderer /path/to/expectations.json` when checking a renderer-enabled APK, and `--forbid-literal` for each known synthetic marker. The checker has explicit limits and does not prove the absence of credentials or configuration. Inspect provenance, build inputs, and endpoint configuration separately. Record the inspection method and results, not private key material. Install the APK and launch the ordinary launcher. Do not inject credentials or fixture configuration into app-private files or launch extras.

At the historical checkout used for this relay-based procedure, the renderer was off by default and required `-PkelpiProductionTerminal=true`. For current builds, follow the [production renderer build instructions](../s04-view/README.md#opt-in-to-production-packaging); the renderer is required by default. Record the renderer publication receipt and, for a historical build, the renderer flag used. Packaging the pane and its libraries does not establish that the ordinary launcher uses them; verify terminal behavior in the walkthrough below.

Use the fixture's generated dedicated RSA client key for public-key authentication. Import `$ROOT/client.pkcs8.pem` through the normal app setup. Verify authorization still invokes the installed relay as a fixed command. Obtain the server's host public key through the private host channel, independently of the connection under test. Enter its supported pin in the app. Record the public fingerprint, not the private key. Set `HOST` to `10.0.2.2` for a standard emulator, or use the private ADB server's `reverse --no-rebind` and `127.0.0.1` as in S07. Keep the private host metadata out of the repository.

Stage the disposable `client.pkcs8.pem` under a new filename in Downloads on the private emulator. Use the same copy for both imports in step 1. Delete it after the second import or during cleanup if the run stops sooner.

The ordinary launcher opens **SSH setup** when no host is saved. In step 1, enter **Host**, **Port**, **Username**, the OpenSSH RSA **SSH host public key**, and the fixture's structured address in **Core terminal address (optional)**. Select **Import private key** and pick the staged file. Compare the displayed **Host fingerprint** with the fixture value. Select **I verified this fingerprint for this host and port** before using **Save & Connect**. Use the fixture's deliberately wrong key and its fingerprint for the negative test only. Do not connect before capturing the first invocation log baseline.

The saved-host screen offers **Connect**, **Disconnect**, and **Remove host**, not pin editing. Chat lists terminal addresses under **Select a session**. Select an address, then use **Message** and **Send**, or **Open terminal** and **Keyboard**. Use **Back to chat** to leave the terminal. The chat **Reconnect** checks an uncertain response; it is distinct from a fresh saved-host **Connect**. The persistent draft acknowledgement is **Draft saved**.

Do not guess screen coordinates or resource IDs. The operator or a separate UI driver must map stable configurable selectors to the actual UI and record the map and app revision. If a required control or observable acknowledgement does not exist, record a blocker. A driver must fail on an absent or ambiguous selector and must not bypass the UI with test-only APIs.

## Checklist

Keep the fixture and a second interactive Core client attached to the structured terminal throughout. Use distinctive synthetic text in each step. Keep logs private.

Watch for every new `$ROOT/fragment-N`, including calls started by terminal prompts and prompts from the second Core client. Replace `N` with the actual model call number and create the matching file with `touch "$ROOT/release-N"` within 20 seconds. For the structured stream, observe the partial text before releasing. The lost acknowledgement does not release the barrier. A nonempty `$ROOT/model-timeouts` fails acceptance even if the response later appears.

Before item 1, use the second Core client to enter `/new` in the structured terminal. Send a distinct synthetic seed prompt, release its model barrier, and wait for the response. This makes the first session resumable. Record its live Core address, Pi PID, process start ticks, and session ID as the original identity. The session ID in `$ROOT/core.json` predates `/new` and is no longer the live ID. Query the fixture bridge for the current Pi identity. Keep the output private:

```sh
	python3 - "$ROOT" <<-'PY'
	import json, pathlib, socket, sys
	with socket.socket(socket.AF_UNIX) as bridge:
	    bridge.settimeout(5)
	    bridge.connect(str(pathlib.Path(sys.argv[1]) / "bridge.sock"))
	    bridge.sendall(b'{"op":"identity"}\n')
	    with bridge.makefile() as reply:
	        identity = json.loads(reply.readline())["identity"]
	print(json.dumps({key: identity[key] for key in ("sessionId", "pid", "startTicks")}))
	PY
```

Repeat the live query whenever the checklist calls for an identity comparison. Compare the Core address and live process information separately through the fixture's private Core client. Do not use the changing leaf ID as the session ID.

1. **Wrong pin and saved profile.** Capture the invocation log baseline before any connection. Set up the profile with the fixture's `wrongHostKey` and select **Save & Connect**. Capture the invocation log again after the rejection. Confirm the app reports host-key rejection and the delta is zero fixed relay invocations. An empty UI or failed authentication alone is not proof. Force-stop the app and reopen its ordinary launcher. Record the saved wrong fingerprint. Select **Remove host**, confirm **Remove**, and recreate the profile with the out-of-band public key and verified fingerprint. Removal deletes local credentials and drafts, so import the fixture key again. Select **Save & Connect**. Force-stop and reopen again, then select **Connect** using the saved profile without re-entering the private key. Confirm both fixture terminal addresses appear and the relay log shows the expected fixed command. Record both restart observations.
2. **Structured stream and terminal roundtrip.** Select the configured terminal. Send a distinct prompt. Hold the synthetic model after its first fragment and confirm the partial text appears before releasing the barrier. Release it and confirm the complete response. Switch to the same terminal and enter a distinct terminal prompt. Release its model barrier and verify its response in the terminal and the second Core client. Compare the original Core address, PID, start ticks, and session ID. Open the unconfigured terminal and confirm terminal input works without a chat composer. Keep unsupported dialogs in the terminal. After terminal activity, return to chat, select **Disconnect**, then select **Connect** for a fresh connection before the next structured prompt. Reselect the configured terminal and verify the original identity; do not assume the old chat binding remains current.
3. **Lost acknowledgement.** Snapshot bridge requests and model calls. Arm one drop after `accepted` and send a new distinct prompt. Confirm the drop control fired and the app reports an uncertain outcome. Release the model response. Select chat **Reconnect** explicitly and recover the original response without resending. Compare the logs before and after reconnect. There must be exactly one `prompt-v4` for that prompt and one corresponding model call. Recovery must use `status` with the original request ID and token, without another prompt submission. A remaining unconsumed marker, missing receipt, or unobserved request log is not a pass.
4. **Saved draft and isolation.** Enter a distinct unsent first draft in the original structured session. Wait for **Draft saved** after entering the draft, not a sleep. Force-stop and reopen the app, reconnect the saved profile, and confirm the first draft returns for the original session. In the second Core client, enter `/new`, send a distinct synthetic seed prompt, release its model barrier, and wait for the response. Record the live second session ID and confirm it differs from the original while the Core address, Pi PID, and start ticks remain unchanged. In Kelpi, select **Disconnect**, then **Connect**, and reselect the configured terminal to refresh its Pi identity. Use this same saved-host connection sequence after each Pi session change in this step, not the chat **Reconnect** action. Confirm the first draft is absent. Enter a distinct unsent second draft and wait for **Draft saved**. In the second Core client, enter `/resume` and select the first session by its seed prompt. Confirm its live session ID is the original. Disconnect and connect Kelpi again, then reselect the configured terminal. Confirm the first draft returns and the second draft is absent. Use `/resume` in the second Core client to return to the second session. Confirm its live ID, reconnect Kelpi, and confirm the second draft returns without the first. Force-stop and reopen Kelpi, connect the saved profile, and confirm the second draft still returns. Resume the first session again in the second Core client, confirm its live ID, and reconnect Kelpi. Confirm the first draft returns without the second. Record both identities and draft acknowledgements. If either session cannot be selected, its identity cannot be verified, or its draft cannot be observed through the ordinary UI, mark the isolation check blocked rather than treating terminal-only access as proof.
5. **Disconnect ownership.** While attached, capture host TCP established connections to the fixture SSH port and the driver's command opens. Select app Disconnect. Confirm the app-owned TCP connections close and every app-owned command open has a matching close. Keep the second Core client attached. Send a new distinct prompt there. Release its model barrier and observe its response in the original session. Compare Core address, PID, start ticks, and session ID with the original first-session values recorded before item 1. A new Pi process or a new Core session does not pass. Command logs alone do not prove TCP closure, and an unrelated SSH client must not be counted as an app-owned connection.

## Record and cleanup

Before stopping the fixture, run `test ! -s "$ROOT/model-timeouts"`. If the command fails, mark the run failed and record the affected call numbers. For each API, record pass, fail, or blocked for every checklist item, with timestamps, selector map, exact artifact revisions, evidence paths, observed request counts, the host fingerprint, and cleanup outcome. Record deviations and failures without copying keys, tokens, prompt logs, or app data into public evidence. The synthetic model does not test a real provider. A lost ACK is not a full network outage. An emulator result is not physical-device evidence.

Uninstall only the test installation. Detach the second client. Stop only the fixture and emulator started for this run, remove its private metadata and any private ADB reverse mapping, and stop the private ADB server. Confirm the fixture context cleaned up its Core, SSH processes, sockets, and keys. Record any cleanup failure.

| Platform | Result | Evidence |
| --- | --- | --- |
| API 26 x86_64 | Pending | Not run |
| API 36 x86_64 | Pending | Not run |
