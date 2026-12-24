# N03 notification fixture

## Status and scope

This fixture posts synthetic events only. It does not connect to a host, detect live events, or demonstrate background delivery. The ordinary launcher has no notification settings or permission request.

The fixture uses the persisted `Hidden` and `Content` choices. `Hidden` requests generic text for every event. `Content` requests the event kind. The event type carries no host, session, detail, prompt, or tool payload. The publisher supplies a generic public version for Android to use when sensitive notification content is hidden. `VISIBILITY_PRIVATE` and the public version do not guarantee that the event kind is hidden when Android is configured to show sensitive content on the lock screen. Android and device-specific notification settings can affect the result.

## Verify on a disposable emulator

Use a fresh API 33 or later AVD with a unique name, no existing Kelpi fixture installation, no previously posted fixture notifications, and no personal data. Do not use a physical device or a shared ADB server. Review the Android SDK license before entering the development shell. Build the fixture separately from terminal opt-ins:

```bash
nix develop -c ./gradlew -PkelpiFixture=true :app:assembleFixture
sha256sum app/build/outputs/apk/fixture/app-fixture.apk
```

Record the APK hash, git revision, emulator image, and Android version. Choose unused private ports and substitute your disposable AVD name. The example uses SDK tools on `PATH`.

```bash
export N03_AVD=n03-disposable
export ANDROID_ADB_SERVER_PORT=15758
export ANDROID_SERIAL=emulator-5610
export ADB_USB=0 ADB_MDNS_AUTO_CONNECT=0 ADB_LOCAL_TRANSPORT_MAX_PORT=5610
adb -P "$ANDROID_ADB_SERVER_PORT" start-server
emulator -avd "$N03_AVD" -port 5610 -no-snapshot &
```

Wait for the emulator to boot and unlock. Run all remaining `adb` commands with the private server and explicit serial:

```bash
adb_n03() { adb -H 127.0.0.1 -P "$ANDROID_ADB_SERVER_PORT" -s "$ANDROID_SERIAL" "$@"; }
adb_n03 emu avd name
adb_n03 shell getprop ro.kernel.qemu
adb_n03 shell getprop ro.build.version.release
adb_n03 shell getprop ro.build.version.sdk
adb_n03 shell pm path --user 0 jp.ydog.kelpi.fixture
```

Stop if the AVD name is not your disposable AVD, `ro.kernel.qemu` is not `1`, the API level is below 33, or `pm path` reports an existing installation. The following command refuses to replace an existing package:

```bash
apk=app/build/outputs/apk/fixture/app-fixture.apk
adb_n03 shell -T pm install -R --user 0 --pkg jp.ydog.kelpi.fixture -S "$(wc -c < "$apk")" < "$apk"
adb_n03 shell am start -n jp.ydog.kelpi.fixture/jp.ydog.kelpi.notificationfixture.NotificationFixtureActivity
```

1. Confirm the screen says synthetic notifications only and that the loaded disclosure is `Hidden`.
2. Tap **Check built notifications**. Confirm the screen reports that the built notification checks passed. This checks the visibility, public version, title, body, and expanded text extras of actual Android `Notification` objects for both choices and all six kinds. It does not check display.
3. Before granting permission, tap **Post Task completed**. Confirm the screen reports that the notification was not submitted. Tap **Inspect active notifications** and confirm the snapshot says `No active notifications`. Tap **Request notification permission** and deny the prompt. Post again and confirm it is not submitted. Tap **Inspect active notifications** again and confirm the snapshot says `No active notifications`.
4. Open Android app notification settings for the fixture and allow notifications. Return to the fixture. If the system suppressed a repeated permission prompt after denial, use the settings screen rather than relying on another prompt.
5. Open **Notification settings**, select **Generic activity**, and tap **Done**. Post each of the six event kinds in turn. Expand the notification shade after each post. Confirm the visible title and body are `Kelpi` and `New activity`.
6. Open **Notification settings**, select **Event kind**, and tap **Done**. Post each of the six event kinds in turn. Confirm the shade shows the matching event kind. Each post replaces the previous fixture notification.
7. Tap **Inspect active notifications** and confirm the last event-kind notification is active and its text contains that event kind. Open **Notification settings**, select **Generic activity**, and tap **Done**. Do not post another notification. Tap **Inspect active notifications** again and confirm the snapshot says `No active notifications`. Check the shade as well. The old event kind must not remain visible.
8. Select **Event kind** again. Force-stop and reopen the fixture with the following commands. Confirm `Content` remains selected. Select **Generic activity** in **Notification settings**, tap **Done**, repeat the commands, and confirm `Hidden` remains selected.

```bash
adb_n03 shell am force-stop jp.ydog.kelpi.fixture
adb_n03 shell am start -n jp.ydog.kelpi.fixture/jp.ydog.kelpi.notificationfixture.NotificationFixtureActivity
```

### Secure lock-screen checks

On the disposable emulator, set a screen lock PIN in Android Settings. Configure lock-screen notifications to show notifications but hide sensitive content. Android settings labels vary by image. If the image cannot expose these controls, record the check as blocked rather than passed.

1. With **Generic activity** selected in **Notification settings**, post each event, lock the emulator, and inspect the lock screen. Unlock between posts. Confirm each visible notification is generic and contains no event kind.
2. Select **Event kind** in **Notification settings** and repeat for all six events. Confirm the lock screen shows the generic public version, `Kelpi` and `New activity`, without the event kind.
3. Change Android's lock-screen setting to allow sensitive notification content. With **Event kind** selected, post each event and inspect the locked screen. Record whether Android shows the event kind.
4. With sensitive content still enabled, select **Generic activity** and repeat for all six events. Confirm the visible text stays generic, without the event kind.

A submitted status means the publisher called Android without reporting an error. It does not confirm display or delivery; Android can block the channel. A not submitted status means the permission or app notification check failed, or Android rejected the call.

Also inspect expanded notifications where Android offers expansion. Record each result separately for the shade, sensitive content hidden, and sensitive content shown. Do not infer lock-screen behavior from the notification shade or a JVM test. A missing notification is not proof of redaction; record it as blocked and inspect the OS and channel settings.

## Cleanup and result record

Only after confirming the serial and AVD name again, uninstall the fixture installed by this procedure and stop the private emulator and ADB server:

```bash
adb_n03 emu avd name
adb_n03 uninstall jp.ydog.kelpi.fixture
adb_n03 emu kill
adb -H 127.0.0.1 -P "$ANDROID_ADB_SERVER_PORT" kill-server
```

Discard the disposable AVD according to your local emulator setup. Record the APK hash, git revision, API level, image, lock-screen settings, permission results, and any blocked checks.

## API 36 result

The fixture built on `451dbde` plus this change had SHA-256 `4c442f9784e5e58578fc7b2de6d0ab89529aa31c0d005db147681c67d91e67cf`. The disposable Android 16 x86_64 emulator used build `BE2A.250530.026.D1` and a screen lock PIN.

- The built Android notification checks passed for all six event kinds under both disclosure settings. Before permission and after explicit denial, the fixture could not post and Android listed no active fixture notification.
- In the unlocked shade, **Generic activity** showed `New activity` for task completion. **Event kind** showed `Input needed` for the input-wait event. Both settings survived separate app process restarts.
- On the secure lock screen, Android displayed `New activity` in both modes with sensitive content disabled. With sensitive content enabled, Android displayed `Input needed` in **Event kind** mode, but **Generic activity** still showed `New activity`.
- Switching from **Event kind** to **Generic activity** removed the active fixture notification without reposting it. The ordinary debug manifest contained neither the fixture activity nor its notification permission.

The shade and lock-screen checks used representative task-completion and input-wait events. The [D01 persistence replay](../d01/README.md) also passed with the new preference encoding after app process restart and an Android reboot. The fixture was uninstalled, and the private ADB server and disposable AVD were removed.

This run does not test real event sources, notification delivery while disconnected, physical devices, or other Android versions.
