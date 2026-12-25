# Verify ordinary-launcher notification settings

Use the ordinary launcher to check the default, persistence after force-stop, and access from SSH setup and a disconnected saved host. Watch for an Android notification permission prompt at both entry points. Do not substitute the fixture. The [synthetic fixture evidence](README.md) covers display in a different build, not these settings, event delivery, or push.

## Prepare

1. Review the [Android SDK license](https://developer.android.com/studio/terms) before entering `nix develop`.
2. Use a disposable API 33 or later emulator with an English UI and no personal data. Follow the [test isolation guide](../test-isolation.md) and use a private ADB server and explicit serial.
3. Confirm that `jp.ydog.kelpi` is not installed on the emulator. Stop if it is installed. Do not clear or uninstall an existing installation.
4. [Prepare the production renderer](../s04-view/README.md#prepare-the-production-renderer). Build the ordinary debug APK without fixture or terminal opt-ins:

   ```bash
   nix develop -c ./gradlew :app:assembleDebug
   sha256sum app/build/outputs/apk/debug/app-debug.apk
   git rev-parse HEAD
   git status --short
   ```

5. Install `app/build/outputs/apk/debug/app-debug.apk` on the verified disposable emulator without replacing an existing package. Use the device launcher to open **Kelpi**. Do not start a fixture activity.
6. Record the revision, worktree changes, APK hash, emulator image, Android version, API level, and device serial. Record the initial Android notification permission state without granting or denying it. A fresh install should have an undecided permission on API 33 or later. If it does not, record the permission check as blocked and use a fresh emulator for a rerun.

Use `adb -H 127.0.0.1 -P <private-port> -s <serial>` for device commands. Verify the serial and package before each force-stop or uninstall.

## Check the default and persistence

1. Watch for an Android notification permission prompt throughout launch and the following steps. Record its timing if one appears. Do not accept or deny it to make the test pass.
2. On SSH setup, open **Activity notification settings**. Confirm the dialog says agent activity delivery is not available yet. If the control is absent, record the default and persistence checks as blocked and stop this section.
3. Confirm that **Generic activity** is selected by default. Record the actual label and selection if they differ.
4. Select **Event kind** and save the choice using the control provided by the app. Close and reopen the settings. Confirm **Event kind** is selected.
5. Force-stop the ordinary app, then reopen **Kelpi** from the device launcher:

   ```bash
   adb -H 127.0.0.1 -P <private-port> -s <serial> shell am force-stop jp.ydog.kelpi
   ```

6. Open the disclosure settings. Confirm **Event kind** remains selected.
7. Select **Generic activity** and save the choice. Force-stop and relaunch again. Confirm **Generic activity** remains selected.
8. Confirm that no notification permission prompt appeared during launch, settings navigation, selection, saving, or either relaunch. Record any prompt as a failure of this check. Do not tap the separate **Connection notification** control's **Allow notifications** button: that explicit action requests permission and is outside this check.

If the settings are absent, the absence of a prompt during launch is only a launch observation. It is not a pass for the settings permission check. Record failures, blocked steps, and actual UI text separately. A selection that appears before force-stop does not prove persistence.

## Check the saved-host entry point

1. On SSH setup, select **Event kind** and close **Activity notification settings**.
2. Add a disposable SSH host through the ordinary launcher. Use a disposable key and a host fingerprint from the isolated test host. Do not use a personal host or key.
3. If the host connects, tap **Disconnect**. If you use a deliberately offline endpoint, force-stop and reopen Kelpi after it saves the host. Confirm that **Saved host** shows the expected host and that its status is **Disconnected**. Do not remove the host.
4. Open **Activity notification settings** from the saved-host screen. Confirm **Event kind** remains selected.
5. Select **Generic activity** and close the settings. Force-stop Kelpi and reopen it. Check that the saved host is disconnected and that **Generic activity** remains selected when you open the settings again.
6. Check that neither visit to the settings requests Android notification permission. Do not tap the separate **Allow notifications** button.

## Record and clean up

Record the fresh default, what persisted after each force-stop, and whether either entry point requested permission. Record the connection state when you opened the settings on the saved-host screen. Mark checks you could not run as blocked.

After confirming the emulator identity and installation, uninstall `jp.ydog.kelpi`. Stop the owned emulator and private ADB server. Remove only the disposable environment created for this run. Record any incomplete cleanup.

## API 36 result: SSH setup

The ordinary debug APK used the application sources recorded in `dad689ee0aef53d6070473652e03fdd40435959e` and the pinned production renderer. Its SHA-256 was `cead88659de73c2415f11f8baf6c2a84bc32b4a806a6f78ff3565535e1887060`. The test used a fresh API 36 default x86_64 emulator (37.3.9, image build `BE2A.250530.026.D1`), a private ADB server, and a loopback-only network namespace.

- **Generic activity** was selected before host setup on a fresh install.
- The settings reopened with **Event kind** selected after force-stop. After switching back and force-stopping again, the settings reopened with **Generic activity** selected.
- No notification permission dialog appeared in the inspected UI states. The app did not have notification permission after the run. Android's `POST_NOTIFICATION` app-op remained `ignore`, and neither `USER_SET` nor `USER_FIXED` was set.

The test uninstalled the app, stopped the emulator and private ADB server, and found no remaining owned listeners. The disposable environment was removed. This run did not save a host, post a notification, or test lock-screen display.

## API 36 result: disconnected saved host

A separate fresh emulator with the same API 36 image ran the same APK. The SSH endpoint was deliberately offline. The test used a disposable RSA host public key and an app-generated client key.

1. On SSH setup, **Generic activity** was selected. The test changed it to **Event kind**, then used **Save & Connect** to save the disposable profile.
2. After force-stop and cold reopen, **Saved host** showed **Disconnected**. Its **Activity notification settings** still showed **Event kind**.
3. The test changed the setting to **Generic activity** from the saved-host screen. After a second force-stop and cold reopen, the host still showed **Disconnected** and its settings still showed **Generic activity**.

No permission prompt appeared at the inspected checkpoints. The test did not monitor the UI continuously. Before and after the run, `POST_NOTIFICATIONS` was ungranted with neither `USER_SET` nor `USER_FIXED`, and its app-op was `ignore`. The test uninstalled Kelpi, stopped the emulator and private ADB server, and found no owned listeners. This run verifies the disconnected saved-host entry point and its preference. It does not verify a live SSH disconnect or notification delivery.
