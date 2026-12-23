# Verify Core without the relay

This check covers the ordinary Android launcher and an existing Core terminal over OpenSSH. It does not cover structured Pi chat. Use a disposable SSH endpoint and a fresh Android emulator. Follow the [test isolation guide](../test-isolation.md) and [relay-free host setup](../../../host/README.md#prepare-ssh-and-core).

1. Start a shell in Core using `hc run --bg sh` on the test host. Leave `HC_SOCKET` unset. Record the live terminal address and PID with `hc get ADDRESS`. Attach to the same terminal with `hc attach ADDRESS` in a second client.
2. Build with `./gradlew -PkelpiProductionTerminal=true :app:assembleDebug`. Install the APK on the isolated emulator and open the ordinary launcher. Import a disposable SSH key and pin the test server's verified host key. No Pi extension or terminal address is required.
3. Connect. Select the existing address and choose **Open terminal**. Print a synthetic marker from the second client. Confirm the marker appears in Kelpi.
4. Select **Back to chat**, then **Disconnect**. Confirm the SSH connection closes. Print another marker from the second client and verify the same terminal address and PID are still live.
5. Connect again. Reopen the same terminal. Confirm the terminal is still usable. Stop the emulator and the host resources created for the test.

## Result

Passed on an Android 16 API 36 x86_64 emulator against Core 0.1.23 and OpenSSH 10.6p2 on x86_64 NixOS. The renderer-enabled debug APK was built from `a6b20a5` before the setup copy change. Its SHA-256 was `8f74ac4cf3d58ac65419070ea718bcd4f1e728fdb5526042704d84c1cc51f9c3`.

The loopback OpenSSH server used disposable credentials and no forced command. It ran under the local unprivileged account with private `HOME` and XDG directories for the test. With `HC_SOCKET` and `HC_SESSION` unset, both clients reached the same default socket in the private runtime directory. The emulator used a private ADB server and an explicit reverse mapping.

Kelpi ran `hc connect`, listed the existing shell, and opened its terminal. Kelpi and a second attached Core client both saw output from commands entered by the other. **Disconnect** closed Kelpi's SSH session and TCP connection. The second client stayed attached and ran another command in the same shell. The terminal address, PID, and process start time stayed the same. After a force-stop and relaunch, Kelpi reopened that terminal using the saved profile.

The emulator, private ADB server, reverse mapping, isolated SSH and Core processes, and scratch files were removed. This run did not test wrong-pin rejection on Android, structured chat, or a physical device.
