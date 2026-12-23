# Verify Pi chat without the relay

Use a disposable Linux SSH host, test keys, a private Core runtime, and an isolated Android emulator. Follow the [test isolation guide](../test-isolation.md) and the [current host setup](../../../host/README.md). Do not use the historical relay fixture for this check.

1. Build and install the ordinary launcher with the renderer enabled: `./gradlew -PkelpiProductionTerminal=true :app:assembleDebug`. Record the APK SHA-256.
2. Use the host's default Core endpoint inside the private runtime. In one directory, start Pi directly in a Core terminal and start a second Pi as the foreground job of a different Core shell. Load the Kelpi extension in both. Start a third terminal without the extension. Use a local synthetic model or a test provider. Attach a second Core client to an existing terminal.
3. Save the disposable SSH host in Kelpi and pin its verified host key. Connect and select both Pi terminals in turn. Send a distinct prompt to each. Verify that each response appears in the selected chat and that switching back preserves the prior response. Open the terminal without the extension. Verify that it does not offer chat.
4. Disconnect Kelpi. Verify that the second Core client can still use the same terminal. Reconnect from the saved profile. Verify that neither prompt is sent again.
5. Repeat with a separate test SSH listener that sets `AllowStreamLocalForwarding no`. Verify that the terminal list and renderer still work and that Kelpi explains why chat is unavailable. Verify that a changed SSH host key blocks the connection.

The [local Pi extension tests](../../../host/README.md#verify-the-extension-locally) separately cover private socket permissions, stale attachments, foreground changes, and status-only recovery after a lost stream. A passing restart check does not prove that Linux reused the same PID.

## API 36 result

The renderer-enabled debug APK from the code in `8e6a958` had SHA-256 `f7731054514eea3d9305d2fea3f4c910e4b31759d54e33cea4d8946c785ca997`. The isolated run used Android 16 (API 36, x86_64), OpenSSH 10.6p2, Core 0.1.23, and Pi 1.10.0. The model endpoint was local and synthetic.

- The direct Pi and the Pi running in the foreground of a shell shared a working directory. Each received one distinct prompt. Android and a second Core client in observe mode showed the matching response for each. Stopping the shell's Pi job hid chat on refresh. Returning the same PID to the foreground restored chat.
- A third Pi without the extension showed the chat-unavailable explanation and no composer. Its terminal opened in the renderer. On a separate SSH listener that denied Unix socket forwarding, the terminal list and renderer still worked. The SSH server recorded the refusal.
- A separate Core client continued using the same shell and PID after Kelpi disconnected. Kelpi reconnected and listed the sessions again.
- After Android displayed the first response fragment, the test stopped the disposable SSH session carrying only that Pi stream. Core stayed connected. **Reconnect** recovered the completed response. The model request log and the Pi session file each contained the prompt once.

The tested APK used the correct host pin. An earlier build rejected a wrong pin before authentication. That APK had SHA-256 `ca566f2123d25593738ca33f36c19413175318c94b8ea7784f79524f91cb0ad2`. This run did not cover a wrong pin on the tested APK, physical Android hardware, actual PID reuse, Pi restart or session replacement in Android, or a lost acknowledgment.

## Review follow-up

The base revision `63713ea` rejected a send to Pi B after Pi A disappeared with an interrupted run. With a separate candidate's socket stalled, that revision also failed to send to a healthy Pi within the test deadline. `DynamicCoreSessionsTest` now checks that B can send in both cases, and that a process reusing A's PID cannot inherit A's pending request.

`PiSocketTrustTest` runs the remote path verifier against real Unix sockets and filesystem entries. It checks that an ownership mismatch or a symlink prevents a StreamLocal open. A separate Linux namespace run also confirmed rejection of a directory with a real foreign UID. The local bridge test verifies that the extension and verifier follow the same account record even when `HOME` differs.

In a virtual minute with Core polling every five seconds, an unchanged missing socket received one SSH probe, with another at the 60-second expiry. The expiry probe found the newly available extension. A reachable binding refreshes after 15 seconds unless its Core candidate changes sooner. Send and recovery bypass both caches.
