# N03 notification fixture

## Status and scope

This fixture posts synthetic events only. It does not connect to a host, detect live events, or demonstrate background delivery. The [ordinary launcher](ordinary-launcher-settings.md) saves the same disclosure preference without posting activity notifications or asking for permission. Its separate SSH connection notification control can request Android notification permission.

The fixture uses the persisted `Hidden` and `Content` choices. `Hidden` requests generic text for every event. `Content` requests the event kind. The event type carries no host, session, detail, prompt, or tool payload. The publisher supplies a generic public version for Android to use when sensitive notification content is hidden. `VISIBILITY_PRIVATE` and the public version do not guarantee that the event kind is hidden when Android is configured to show sensitive content on the lock screen. Android and device-specific notification settings can affect the result.

## Verify on a disposable emulator

Use a fresh API 33 or later AVD with a unique name, no existing Kelpi fixture installation, no previously posted fixture notifications, and no personal data. Do not use a physical device or a shared ADB server. Review the Android SDK license before entering the development shell. The shell can install a pre-commit hook in the shared Git directory. Use a separate clone or an isolated hooks path if that directory must not change. Build the fixture separately from terminal opt-ins:

```bash
nix develop -c ./gradlew -PkelpiFixture=true :app:assembleFixture
sha256sum app/build/outputs/apk/fixture/app-fixture.apk
```

Record the APK hash, git revision, emulator image, and Android version. Choose unused private ports and substitute your disposable AVD name. The example uses SDK tools on `PATH`. The ADB transport port is one greater than the emulator console port.

For an offline run, first create an exclusive user, mount, and network namespace. Create a fresh private directory outside `/tmp` for the AVD and home. Copy the built APK into it before entering the namespace, and export `apk` as that copy's absolute path. Set `HOME`, `ANDROID_USER_HOME`, and `ANDROID_AVD_HOME` to new directories inside it. Do not rely on `TMPDIR` alone: the emulator can write its crash database under `/tmp/android-$USER` even when `TMPDIR` is set. For example, enter a namespace and isolate `/tmp` before starting the emulator:

```bash
# Run these commands in the host shell.
export N03_HOST_NAMESPACES="$(readlink /proc/self/ns/{user,mnt,net})"
unshare -Urnm bash
# Run the remaining commands in the new shell. Stop if any command fails.
readlink /proc/self/ns/{user,mnt,net}
printf '%s\n' "$N03_HOST_NAMESPACES"
mount --make-rprivate /
mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs /tmp
findmnt -T /tmp
ip link set lo up
ip -br link
ip route
ip -6 route
```

Each of the three namespace IDs must differ from the corresponding host ID. Verify that `/tmp` is the new `tmpfs` mount and that the new network namespace has only loopback and no routes. Use `ss -lnt` to check that the selected ports have no listeners. Stop if you cannot establish the isolation boundary. Do not use a shared ADB server or an existing AVD as a fallback.

For the recorded image, create an AVD named `n03-disposable` from the locally installed `system-images;android-36;default;x86_64` in the new `ANDROID_AVD_HOME`. Use `avdmanager create avd -n n03-disposable -k 'system-images;android-36;default;x86_64'` if `avdmanager` is available. Otherwise, use the two `.ini` file definitions in the [N02 replay](../n02/replay.sh) with the N03 name and local image path. Do not run the N02 probe.

```bash
export N03_AVD=n03-disposable
export ANDROID_ADB_SERVER_PORT=15758
export ADB_SERVER_SOCKET=tcp:127.0.0.1:$ANDROID_ADB_SERVER_PORT
export ANDROID_SERIAL=emulator-5610
export ADB_USB=0 ADB_MDNS_AUTO_CONNECT=0 ADB_LOCAL_TRANSPORT_MAX_PORT=5611
unset ADB_VENDOR_KEYS ANDROID_PREFS_ROOT ANDROID_SDK_HOME
adb -P "$ANDROID_ADB_SERVER_PORT" start-server
adb -P "$ANDROID_ADB_SERVER_PORT" devices -l
# Continue only if this private server lists no devices.
emulator -avd "$N03_AVD" -port 5610 -no-window -no-audio -no-snapshot -gpu swiftshader_indirect &
```

Wait for the emulator to boot and unlock. Run `adb -P "$ANDROID_ADB_SERVER_PORT" devices -l` again and stop unless the only listed transport is `emulator-5610` in the `device` state. Run all remaining device commands with the private server and explicit serial:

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
apk=${apk:-app/build/outputs/apk/fixture/app-fixture.apk}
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

On the disposable emulator, set a screen lock PIN in Android Settings. Verify that the credential is required and that the keyguard is locked during each lock-screen observation. Configure lock-screen notifications to show notifications but hide sensitive content. Android settings labels vary by image. If the image cannot expose these controls, record the check as blocked rather than passed.

1. With **Generic activity** selected in **Notification settings**, post each event, lock the emulator, and inspect the lock screen. Unlock between posts. Confirm each visible notification is generic and contains no event kind.
2. Select **Event kind** in **Notification settings** and repeat for all six events. Confirm the lock screen shows the generic public version, `Kelpi` and `New activity`, without the event kind.
3. Change Android's lock-screen setting to allow sensitive notification content. With **Event kind** selected, post each event and inspect the locked screen. Record whether Android shows the event kind.
4. With sensitive content still enabled, select **Generic activity** and repeat for all six events. Confirm the visible text stays generic, without the event kind.

A submitted status means the publisher called Android without reporting an error. It does not confirm display or delivery; Android can block the channel. A not submitted status means the permission or app notification check failed, or Android rejected the call.

Inspect the rendered screen for each event, including expanded notifications where Android offers expansion. For a headless emulator, use `adb_n03 shell input tap`, `input swipe`, and `input keyevent` to operate the screens. Set `capture` to a file in the owned private directory. The command `adb_n03 exec-out screencap -p > "$capture"` captures a frame. Inspect that image for legibility and occlusion. For each capture, first check that the fixture reports submission of the event you just posted. Otherwise, exclude the capture rather than attributing the preceding notification to the new event. Record the observations without publishing raw captures. A System UI accessibility hierarchy can help locate the notification, but it does not by itself prove that the text is legible or unobscured. Record collapsed and expanded results separately for the shade, sensitive content hidden, and sensitive content shown. Do not infer visible text from app-supplied notification extras or a JVM test. Do not infer lock-screen behavior from the notification shade. A missing notification is not proof of redaction; record it as blocked and inspect the OS and channel settings.

## Cleanup and result record

Only after confirming the serial and AVD name again, uninstall the fixture installed by this procedure and stop the private emulator and ADB server:

```bash
adb_n03 emu avd name
adb_n03 uninstall jp.ydog.kelpi.fixture
adb_n03 emu kill
adb -H 127.0.0.1 -P "$ANDROID_ADB_SERVER_PORT" kill-server
```

Confirm that the owned emulator and ADB server have exited before discarding the AVD. For an offline run, leave the namespace after those processes exit. From the host, remove only the private directory created for this run. Verify cleanup before reporting it. Record the APK hash, git revision, API level, image, lock-screen settings, permission results, and any blocked checks.

## Replay the API 36 display matrix

[The capture driver](matrix.py) runs **inside** the disposable environment above. It does not create the environment, grant permission, or judge screenshots. Use the [isolation guide](../test-isolation.md). Copy the script beside the APK before mounting the private `/tmp`. Use the documented AVD name, serial and ports, the N02 AVD configuration with `hw.lcd.density=340` (1080 × 1920), and an English UI. This fits every Post button and the status on one screen. The driver stops rather than tapping a missing or ambiguous target.

Resolve `ANDROID_HOME` with `nix develop`. The flake supplies ADB but not the emulator or image. Use a separately installed API 36 default x86_64 image and emulator. Keep the host namespace IDs exported from before `unshare`. Only after checking the empty server, sole transport, AVD identity, API, fresh installation and unlocked fixture as above, run these commands from the private directory. The PIN is disposable. Stop on any error.

```bash
set -e
export N03_BOOT_ID="$(adb_n03 shell cat /proc/sys/kernel/random/boot_id)"
adb_n03 shell pm grant jp.ydog.kelpi.fixture android.permission.POST_NOTIFICATIONS
adb_n03 shell settings put system screen_off_timeout 600000
adb_n03 shell settings put secure lock_screen_show_notifications 1
adb_n03 shell settings put secure lock_screen_allow_private_notifications 0
adb_n03 shell locksettings set-pin 2468
adb_n03 shell locksettings verify --old 2468
for key in window_animation_scale transition_animation_scale animator_duration_scale; do
  adb_n03 shell settings put global "$key" 0
done
python3 matrix.py Hidden  0 H0
python3 matrix.py Content 0 C0
python3 matrix.py Content 1 C1
python3 matrix.py Hidden  1 H1
```

The second argument sets Android's sensitive-content switch. Each new output directory contains event folders 1–6 in the table order below. For each event the driver force-stops the fixture, checks that its notification is gone, relaunches it and requires `Setting loaded` and the requested disclosure. It taps the current Post label, requires the exact `Submitted: <event>. Display is not confirmed.` status and checks for one active fixture notification. It saves the submission screen before leaving the app.

With private content disabled, inspect both shade frames for that post, then the locked frame. With private content enabled, inspect the new submission and locked frame only. Check the text, arrows, closed padlock and any occlusion in the images. Reject incomplete groups, stale statuses and overlays. A completed script alone is not a display result. Test lock-screen expansion separately, then follow the cleanup procedure above.

## API 36 synthetic display matrix at 21aa540

This run used the offline fixture APK built at clean revision `21aa540d977e116cc6214060e61668f93039ac06`. The worktree APK and private copy both matched SHA-256 `49f975fa402221be987b56283990a6201dc9356aa9adcce17ef653a8bbd5df51`. The SDK from `nix develop --offline` was `/nix/store/zvxbipk1rjhql8yydgg7qy6bfbiv7w4z-androidsdk/libexec/android-sdk`. Its ADB operated a fresh Android 16 AVD (emulator 37.3.9, API 36 default x86_64 revision 2, build `BE2A.250530.026.D1`). The private network had only loopback and no routes. The fixture was absent before installation. Android reported notification permission granted after `pm grant`.

The table records rendered bodies. Every notification showed **Kelpi**. Each shade cell covers two separately inspected frames: expanded first, then collapsed. Both showed the same body. The lock columns record collapsed views only. **Hide** and **Show** are Android settings, not fixture preferences.

| Synthetic event | Fixture | Shade (both) | Locked: Hide | Locked: Show |
| --- | --- | --- | --- | --- |
| Task completed | Hidden | New activity | New activity | New activity |
| Task completed | Content | Task completed | New activity | Task completed |
| Input needed | Hidden | New activity | New activity | New activity |
| Input needed | Content | Input needed | New activity | Input needed |
| Processing interrupted | Hidden | New activity | New activity | New activity |
| Processing interrupted | Content | Processing interrupted | New activity | Processing interrupted |
| Session ended | Hidden | New activity | New activity | New activity |
| Session ended | Content | Session ended | New activity | Session ended |
| Terminal bell | Hidden | New activity | New activity | New activity |
| Terminal bell | Content | Terminal bell | New activity | Terminal bell |
| Terminal notification | Hidden | New activity | New activity | New activity |
| Terminal notification | Content | Terminal notification | New activity | Terminal notification |

The 72 screenshots comprised 24 fresh submission controls, 12 expanded and 12 collapsed shade views, and 24 collapsed lock-screen views. Review matched the disclosure and exact submitted event to the notification images, including Session ended and Terminal bell. No rows use earlier attempts. The hierarchy located controls and checked status, not rendered text.

Android rejected an incorrect PIN and accepted the configured PIN. For every locked capture, the screen showed a closed padlock, `dumpsys trust` reported `deviceLocked=1` before and after capture, and the settings read back as `lock_screen_show_notifications=1` and `lock_screen_allow_private_notifications=0` (Hide) or `1` (Show). The driver verified unlock between posts.

**Expanded lock screen: blocked.** In a separate setup check, tapping the locked notification's down arrow opened the shade with quick settings while the device remained locked. This is not an expanded lock-screen result. This run does not establish ordinary-launcher behavior, physical-device behavior, delivery or full N03 acceptance.

### Independent cleanup check

The final identity guard stopped the normal uninstall sequence. There is no confirmed in-guest uninstall. The exit handler stopped the owned emulator and ADB server and found no listeners on 5610, 5611 or 15758. The fixture was discarded with the disposable AVD.

From the host, the launcher (800768), ADB (800838) and emulator (800856) matched the recorded user, mount and network namespaces before teardown. All three PIDs disappeared from `/proc`. The first `lsns` check still counted one process. A subsequent host check found none of the three namespaces (4026533056, 4026533057, 4026533058). The private directory containing the AVD, home, APK copy and captures was removed and its absence verified.

## API 36 display coverage attempt

The fixture was built from clean revision `9310cd27fc23f12c716be420167d969e2234c796`. Its APK SHA-256 was `7d488f0b9e27f80b83667ba4ec301a9333d042bd85e39027726d00756665fe54`. The emulator used the API 36 default x86_64 system image, revision 2, Android 16 build `BE2A.250530.026.D1`. The fixture was installed on a fresh AVD using a private ADB server. A private network namespace had only loopback and no routes. No SSH host or external service was used.

An earlier setup attempt stopped before installation when the emulator logged a crash database path under the host's `/tmp/android-$USER`. A private `TMPDIR` did not redirect that path. The attempt produced no display evidence. It is unknown whether the process wrote to the shared path, and cleanup left it untouched. The subsequent AVD used a private `/tmp` mount.

The fixture reported that its built-notification checks passed. Before permission and after denial, the task-completion post was not submitted and the active snapshot was empty. Notifications were then enabled in Android settings. These checks do not establish display.

In the unlocked, expanded shade, rendered screenshots showed `Kelpi` and `New activity` for **Input needed** and **Processing interrupted** with **Generic activity** selected. They showed `Kelpi` and `Input needed` for **Input needed** with **Event kind** selected. Each observation was matched to the fixture's submission status. Collapsed views were not checked. Other early captures were excluded because the event submission was not established.

With a PIN set, the following collapsed lock-screen notifications were visible in screenshots. The screen showed a closed lock icon, and System UI reported that the device was locked. Android's sensitive-content setting was read separately.

| Event | Fixture disclosure | Sensitive content | Visible text |
| --- | --- | --- | --- |
| Input needed | Event kind | Show | `Kelpi`, `Input needed` |
| Input needed | Event kind | Hide | `Kelpi`, `New activity` |
| Input needed | Generic activity | Hide | `Kelpi`, `New activity` |
| Input needed | Generic activity | Show | `Kelpi`, `New activity` |
| Task completed | Generic activity | Show | `Kelpi`, `New activity` |
| Processing interrupted | Generic activity | Show | `Kelpi`, `New activity` |
| Session ended | Generic activity | Show | `Kelpi`, `New activity` |
| Terminal bell | Generic activity | Show | `Kelpi`, `New activity` |
| Terminal notification | Generic activity | Show | `Kelpi`, `New activity` |
| Task completed | Event kind | Show | `Kelpi`, `Task completed` |

The run verified 3 of 12 expanded-shade combinations and 10 of 24 collapsed lock-screen combinations. All combinations not listed above were unverified. No collapsed-shade observations were made. Expanded lock-screen verification was blocked: the expansion attempt opened the shade. One **Session ended** attempt was excluded because the fixture still showed the preceding event as submitted. The table records a later verified submission. Do not treat a missing or unattributed notification as proof of redaction.

After checking the AVD name and emulator identity again, the fixture was uninstalled. The owned emulator and private ADB server were stopped. No processes remained in their network or mount namespace, and neither namespace appeared in `lsns`. The owned private AVD, home, and capture directory was removed. The private Gradle cache used for the offline build was also removed.

## Earlier API 36 result

The prior record identified the fixture as built on `451dbde` plus a change, but did not identify the exact patch. Its APK SHA-256 was `4c442f9784e5e58578fc7b2de6d0ab89529aa31c0d005db147681c67d91e67cf`. The disposable Android 16 x86_64 emulator used build `BE2A.250530.026.D1` and a screen lock PIN.

- The built Android notification checks passed for all six event kinds under both disclosure settings. Before permission and after explicit denial, the fixture could not post and Android listed no active fixture notification.
- In the unlocked shade, **Generic activity** showed `New activity` for task completion. **Event kind** showed `Input needed` for the input-wait event. Both settings survived separate app process restarts.
- On the secure lock screen, Android displayed `New activity` in both modes with sensitive content disabled. With sensitive content enabled, Android displayed `Input needed` in **Event kind** mode, but **Generic activity** still showed `New activity`.
- Switching from **Event kind** to **Generic activity** removed the active fixture notification without reposting it. The ordinary debug manifest contained neither the fixture activity nor its notification permission.

The shade and lock-screen checks used representative task-completion and input-wait events. The [D01 persistence replay](../d01/README.md) also passed with the new preference encoding after app process restart and an Android reboot. The fixture was uninstalled, and the private ADB server and disposable AVD were removed.

This run does not test real event sources, notification delivery while disconnected, physical devices, or other Android versions.
