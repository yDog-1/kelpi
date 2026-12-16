# D01 persistence evidence

## Scope

`DraftStore` is a storage component, not an integrated chat or settings screen. It stores one notification disclosure choice and unsent text. The default disclosure is `Hidden`. The notification UI and its disclosure policy remain N03 work. The store does not accept chat events, tool results, SSH keys, or credentials as data types. Callers must not pass those values as drafts.

A draft key combines a stable host profile ID with the Pi session ID from S01. The future profile owner must supply a durable profile ID, not a terminal name, process ID, or branch ID. Each draft is limited to 65,536 UTF-16 code units. Clearing a draft removes that key and is safe to repeat. Settings and drafts use SQLite transactions for atomic individual updates. Database errors propagate to the caller. Oversized input is rejected without replacing the previous draft. Unknown database versions are rejected rather than erased.

The database is in Android's `no_backup` directory. The store does not add encryption and is not suitable for SSH credentials. Disk I/O is synchronous, so integration must use a background thread and surface failures.

## Verification

Two consecutive replays passed on the disposable Android 16 API 36 x86_64 AVD `d01-safe-live.pzdCc1fR`. The emulator used console port 16642, ADB transport port 16643, and private ADB server port 36513. Each replay checked the following:

- A fresh store returned the hidden disclosure default. Three synthetic drafts and the content disclosure setting were saved.
- After `am force-stop`, the verifier recovered each draft for two hosts sharing one session ID and two sessions on one host. It cleared one draft twice without affecting the others. It rejected an oversized replacement and retained the original text.
- After an Android reboot, a fresh app process recovered the setting and remaining drafts. The cleared draft remained absent.
- A read-only inspection of the private database found only the expected synthetic draft rows, one disclosure setting, and Android's metadata table. The file was in `no_backup`.
- The script removed its fixture APK and confirmed Kelpi was absent before the next replay.

The guard refused a preinstalled APK without changing its install path or an app-private sentinel file. Android also rejected a direct `pm install -R` over that APK. The script rejected a missing or non-emulator serial, a missing or default ADB server port, and a mismatched AVD name.

`./gradlew --offline --no-daemon ktlintCheck :app:testDebugUnitTest :app:assembleDebug` passed against herdr-kt commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`. The JVM tests do not exercise this store. This is storage-only evidence. It does not verify UI wiring, backup transport behavior, disk-full recovery, or chat retention elsewhere in the app. No physical device or production host was used.

## S03 integration replay

On S03 base `8ef5012`, the combined debug APK passed the D01 replay and the full `scripts/s03-chat-smoke.py` replay on a disposable API 36 emulator in a private network namespace. The D01 preinstall guard preserved a synthetic sentinel. Both replay scripts removed their fixtures. The owned emulator and ADB server exited, and their listeners were gone.

The debug APK SHA-256 was `61ce2493163312d5ff2cc2fd7905a43de4ca67957ad6714267f3822c3889bab3`. `./gradlew --offline --no-daemon ktlintCheck :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease` passed with the pinned SDK publication. The merged debug manifest contains `ChatDriverActivity` and `DraftStoreVerifier`. The merged release manifest contains neither.

## After reboot

`sys.boot_completed` can report `1` before Android unlocks user 0. With user 0 held at the lock screen on the API 36 AVD, the original runner got `result=0` for `CHECK_CLEARED`. Android's broadcast history showed no dispatch to the receiver. The receiver is not Direct Boot aware, and the database uses credential-encrypted storage.

The runner waits for user 0 to reach `RUNNING_UNLOCKED`, confirms the original fixture's identity, and sends `CHECK_CLEARED` once. `result=42` means the verifier passed. `result=43` includes the failed synthetic check or the exception type, without stored values. `result=0` means the verifier did not report an outcome. The runner fails on any result other than `42`.

The updated runner passed after a test unlock and in three consecutive replays without a lock screen credential. Each replay started with no fixture installed, confirmed a new Android boot ID, and verified the exact settings and drafts in SQLite. The preinstalled APK guard still preserved the install path and sentinel file.

## Replay on a disposable AVD

From the repository root, [publish the pinned SDK](../../../AGENTS.md#set-up-and-run) and build the fixture APK with `./gradlew -PkelpiFixture=true :app:assembleFixture`. The APK is `app/build/outputs/apk/fixture/app-fixture.apk`, with package `jp.ydog.kelpi.fixture`. Use a fresh Android 16 API 36 AVD with a unique name and no existing Kelpi data. Pick unused ports for the ADB server, the emulator console, and the emulator ADB transport. The example assumes `adb` and `emulator` from the Android SDK are on `PATH`.

```bash
export D01_AVD=d01-replay-example  # Replace with your disposable AVD name.
export ANDROID_ADB_SERVER_PORT=36513
export ANDROID_SERIAL=emulator-16642
export ADB="$(command -v adb)"
ADB_MDNS_AUTO_CONNECT=0 "$ADB" -P "$ANDROID_ADB_SERVER_PORT" --one-device d01-no-usb start-server
emulator -avd "$D01_AVD" -ports 16642,16643 -no-snapshot &
```

Wait for Android to finish booting and for user 0 to unlock, then run `docs/evidence/d01/verify.sh`. Run it again on the same idle AVD to check that it left no fixture behind. The script force-stops the app, reboots Android, and removes only the APK it installed. Do not use another tool to modify the AVD during replay. If an interruption leaves an install the script cannot safely identify, discard the disposable AVD and use a fresh one.

To check the preinstalled-app guard, run the following on the same disposable AVD after a successful replay. The commands install a separate synthetic test APK and remove it only if the guard refuses to seed and its data stays intact.

```bash
(
    set -euo pipefail
    [[ $ANDROID_SERIAL =~ ^emulator-[1-9][0-9]{0,4}$ ]]
    [[ $ANDROID_ADB_SERVER_PORT =~ ^[1-9][0-9]{0,4}$ && $ANDROID_ADB_SERVER_PORT != 5037 ]]
    device=("$ADB" -H 127.0.0.1 -P "$ANDROID_ADB_SERVER_PORT" -s "$ANDROID_SERIAL")
    reply=$("${device[@]}" emu avd name | tr -d '\r')
    [[ ${reply%%$'\n'*} == "$D01_AVD" ]]
    [[ $("${device[@]}" shell getprop ro.kernel.qemu) == 1 ]]
    apk=app/build/outputs/apk/fixture/app-fixture.apk
    package=jp.ydog.kelpi.fixture
    "${device[@]}" shell -T pm install -R --user 0 --pkg "$package" -S "$(wc -c < "$apk")" < "$apk"
    "${device[@]}" shell run-as "$package" sh -c '"echo preexisting-sentinel > untouched"'
    before=$("${device[@]}" shell pm path --user 0 "$package")
    if output=$(docs/evidence/d01/verify.sh 2>&1); then exit 1; fi
    printf '%s\n' "$output" | grep -F 'Refusing to seed: Kelpi is already installed'
    [[ $("${device[@]}" shell pm path --user 0 "$package") == "$before" ]]
    [[ $("${device[@]}" shell run-as "$package" cat untouched) == preexisting-sentinel ]]
    "${device[@]}" uninstall "$package"
)
```

The fixture verifier is exported for ADB-driven verification and is absent from debug and release builds. The fixture APK does not include the production terminal renderer AAR. To build ordinary APKs with that AAR, run `./gradlew -PkelpiProductionTerminal=true :app:assembleDebug :app:assembleRelease` separately. Do not combine `-PkelpiFixture=true` with `-PkelpiTerminal=true`, `-PkelpiS05=true`, `-PkelpiS06=true`, or `-PkelpiProductionTerminal=true`. Run each isolated variant in a separate Gradle invocation. Unset flags and flags set to `false` are allowed.

The S03 chat driver labels its terminal actions as simulated; they do not interact with a remote terminal. For the S03 chat replay, build the same fixture APK and run `python3 scripts/s03-chat-smoke.py /path/to/adb SERVER_PORT emulator-NNNN` from the repository root on a clean private emulator.
