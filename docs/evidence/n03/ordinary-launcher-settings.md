# Verify ordinary-launcher notification settings

**Status: unrun.** This is a manual procedure, not a result. If the ordinary launcher has no disclosure control, record the settings checks as blocked. Do not substitute the fixture.

This procedure checks the default disclosure, persistence of both choices after force-stop, and whether opening and changing the disclosure settings requests Android notification permission. It does not test notification display, event delivery, lock-screen redaction, or push. The existing [synthetic fixture evidence](README.md) covers a different app build.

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

Use `adb -s <serial>` with the private server for device commands below. Verify the serial and package before each force-stop. Never force-stop or uninstall a package on an unverified device.

## Check the default and persistence

1. Watch for an Android notification permission prompt throughout launch and the following steps. Record its timing if one appears. Do not accept or deny it to make the test pass.
2. On SSH setup, open **Activity notification settings**. Confirm the dialog says agent activity delivery is not available yet. If the control is absent, record the default and persistence checks as blocked and stop this section.
3. Confirm that **Generic activity** is selected by default. Record the actual label and selection if they differ.
4. Select **Event kind** and save the choice using the control provided by the app. Close and reopen the settings. Confirm **Event kind** is selected.
5. Force-stop the ordinary app, then reopen **Kelpi** from the device launcher:

   ```bash
   adb -s <serial> shell am force-stop jp.ydog.kelpi
   ```

6. Open the disclosure settings. Confirm **Event kind** remains selected.
7. Select **Generic activity** and save the choice. Force-stop and relaunch again. Confirm **Generic activity** remains selected.
8. Confirm that no notification permission prompt appeared during launch, settings navigation, selection, saving, or either relaunch. Record any prompt as a failure of this check. Do not tap the separate **Connection notification** control's **Allow notifications** button: that explicit action requests permission and is outside this check.

If the settings are absent, the absence of a prompt during launch is only a launch observation. It is not a pass for the settings permission check. Record failures, blocked steps, and actual UI text separately. A selection that appears before force-stop does not prove persistence.

## Record and clean up

Record pass, fail, or blocked for each of: fresh default, **Event kind** after force-stop, **Generic activity** after force-stop, and no permission request throughout the settings flow. Include observations, any prompt, and the environment details above. Do not report unobserved checks as passed.

After confirming the emulator identity and that this procedure installed the package, uninstall `jp.ydog.kelpi`, stop the owned emulator and private ADB server, and remove only the disposable environment created for this run. Verify cleanup and record any incomplete cleanup.
