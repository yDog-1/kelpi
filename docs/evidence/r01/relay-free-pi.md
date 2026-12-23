# Verify Pi chat without the relay

Use a disposable Linux SSH host, test keys, a private Core runtime, and an isolated Android emulator. Follow the [test isolation guide](../test-isolation.md) and the [current host setup](../../../host/README.md). Do not use the historical relay fixture for this check.

1. Build and install the ordinary launcher with the renderer enabled: `./gradlew -PkelpiProductionTerminal=true :app:assembleDebug`. Record the APK SHA-256.
2. Use the host's default Core endpoint inside the private runtime. In one directory, start Pi directly in a Core terminal and start a second Pi as the foreground job of a different Core shell. Load the Kelpi extension in both. Start a third terminal without the extension. Use a local synthetic model or a test provider. Attach a second Core client to an existing terminal.
3. Save the disposable SSH host in Kelpi and pin its verified host key. Connect and select both Pi terminals in turn. Send a distinct prompt to each. Verify that each response appears in the selected chat and that switching back preserves the prior response. Open the terminal without the extension. Verify that it does not offer chat.
4. Disconnect Kelpi. Verify that the second Core client can still use the same terminal. Reconnect from the saved profile. Verify that neither prompt is sent again.
5. Repeat with a separate test SSH listener that sets `AllowStreamLocalForwarding no`. Verify that the terminal list and renderer still work and that Kelpi explains why chat is unavailable. Verify that a changed SSH host key blocks the connection.

The [local Pi extension tests](../../../host/README.md#verify-the-extension-locally) separately cover private socket permissions, stale attachments, foreground changes, and status-only recovery after a lost stream. A passing restart check does not prove that Linux reused the same PID.
