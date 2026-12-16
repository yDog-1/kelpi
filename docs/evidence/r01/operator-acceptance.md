# R01 operator acceptance recipe

Status: **pending**. This is a procedure, not a record of a passed run. The ordinary app APIs and UI needed for R01 acceptance remain pending. Do not substitute the S07 SSH dispatcher for the installed R01 relay and call that an R01 pass.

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

The renderer is off by default in ordinary debug and release APKs. Follow the [production renderer build instructions](../s04-view/README.md#opt-in-to-production-packaging) and set `-PkelpiProductionTerminal=true` for the ordinary APK under test. Record the option and the renderer publication receipt. Packaging the pane and its libraries does not establish that the ordinary launcher uses them; verify terminal behavior in the walkthrough below.

Use the fixture's generated dedicated RSA client key for public-key authentication. Import `$ROOT/client.pkcs8.pem` through the normal app setup. Verify authorization still invokes the installed relay as a fixed command. Obtain the server's host public key through the private host channel, independently of the connection under test. Enter its supported pin in the app. Record the public fingerprint, not the private key. Set `HOST` to `10.0.2.2` for a standard emulator, or use the private ADB server's `reverse --no-rebind` and `127.0.0.1` as in S07. Keep the private host metadata out of the repository.

Do not guess screen coordinates or resource IDs. The operator or a separate UI driver must map stable configurable selectors to the actual normal UI for profile creation, key import, host pin, connect, session selection, chat, terminal, save acknowledgement, reconnect, and disconnect. Record the selector map and app revision. If a required control or observable acknowledgement does not exist, record a blocker. A driver must fail on an absent or ambiguous selector and must not bypass the UI with test-only APIs.

## Checklist

Keep the fixture and a second interactive Core client attached to the structured terminal throughout. Record the original Core address, Pi PID, process start ticks, and session ID. Use distinctive synthetic text in each step. Keep logs private.

Watch for every new `$ROOT/fragment-N`, including calls started by terminal prompts and prompts from the second Core client. Replace `N` with the actual model call number and create the matching file with `touch "$ROOT/release-N"` within 20 seconds. For the structured stream, observe the partial text before releasing. The lost acknowledgement does not release the barrier. A nonempty `$ROOT/model-timeouts` fails acceptance even if the response later appears.

1. **Wrong pin and saved profile.** Before any correct connection, configure a wrong host pin and connect. Capture the invocation log baseline and after the rejection. Confirm the app reports host-key rejection and the delta is zero fixed relay invocations. An empty UI or failed authentication alone is not proof. Force-stop the app, reopen its ordinary launcher, correct the pin using the out-of-band value, and connect. Force-stop and reopen again, then connect using the saved profile without re-entering the private key. Confirm both fixture terminal addresses appear and the relay log shows the expected fixed command. Record both restart observations.
2. **Structured stream and terminal roundtrip.** Select the configured terminal. Send a distinct prompt. Hold the synthetic model after its first fragment and confirm the partial text appears before releasing the barrier. Release it and confirm the complete response. Switch to the same terminal and enter a distinct terminal prompt. Release its model barrier and verify its response in the terminal and the second Core client. Compare the original Core address, PID, start ticks, and session ID. Open the unconfigured terminal and confirm terminal input works without a chat composer. Keep unsupported dialogs in the terminal.
3. **Lost acknowledgement.** Snapshot bridge requests and model calls. Arm one drop after `accepted` and send a new distinct prompt. Confirm the drop control fired and the app reports an uncertain outcome. Release the model response. Reconnect explicitly and recover the original response. Compare the logs before and after reconnect. There must be exactly one `prompt-v4` for that prompt and one corresponding model call. Recovery must use `status` with the original request ID and token, without another prompt submission. A remaining unconsumed marker, missing receipt, or unobserved request log is not a pass.
4. **Saved draft and isolation.** Enter a distinct unsent draft in the structured session. Wait for an explicit save acknowledgement, not a sleep. Force-stop and reopen the app, reconnect the saved profile, and confirm the draft returns for the same session. Switch to a different profile or session with a distinct stable identity and confirm it does not expose that draft. Return to the original and confirm it remains. Record the acknowledgement and both identities. If the UI has no observable save acknowledgement, this check is blocked.
5. **Disconnect ownership.** While attached, capture host TCP established connections to the fixture SSH port and the driver's command opens. Select app Disconnect. Confirm the app-owned TCP connections close and every app-owned command open has a matching close. Keep the second Core client attached. Send a new distinct prompt there. Release its model barrier and observe its response in the original session. Compare Core address, PID, start ticks, and session ID with the initial values. A new Pi process or a new Core session does not pass. Command logs alone do not prove TCP closure, and an unrelated SSH client must not be counted as an app-owned connection.

## Record and cleanup

Before stopping the fixture, run `test ! -s "$ROOT/model-timeouts"`. If the command fails, mark the run failed and record the affected call numbers. For each API, record pass, fail, or blocked for every checklist item, with timestamps, selector map, exact artifact revisions, evidence paths, observed request counts, the host fingerprint, and cleanup outcome. Record deviations and failures without copying keys, tokens, prompt logs, or app data into public evidence. The synthetic model does not test a real provider. A lost ACK is not a full network outage. An emulator result is not physical-device evidence.

Uninstall only the test installation. Detach the second client. Stop only the fixture and emulator started for this run, remove its private metadata and any private ADB reverse mapping, and stop the private ADB server. Confirm the fixture context cleaned up its Core, SSH processes, sockets, and keys. Record any cleanup failure.

| Platform | Result | Evidence |
| --- | --- | --- |
| API 26 x86_64 | Pending | Not run |
| API 36 x86_64 | Pending | Not run |
