# R01: imported SSH key and LocalTransport on Android 8.0 (API 26)

**Logs unknown.** Preflight found Android `chatty` suppression indicators. Neither lease established continuous coverage from before key generation through the last check. There is no negative log result. A [separate live control](storage-api26-log-control.md) later found suppression between its start and end markers without installing Kelpi. That control did not scan for key material.

OpenSSH accepted the imported RSA key on a new connection after a force-stop. In a separate offline lease, the saved profile survived restart but did not return after reinstall or explicit restore. LocalTransport restored the independent positive canary and neither negative control. No private-key marker matched in the sampled app files. See the [sanitized observations](storage-api26.txt) for fingerprints, PIDs, ports, scan counts and restore results.

These results apply only to the tested debug APK, emulator image and local transport. They do not establish full K02, R01 or release acceptance. The authenticated lease did not test backup. The offline lease did not authenticate or prove that its saved key could sign. Neither check covers Keystore contents, memory, transient files, other encodings, short fragments, physical devices, cloud backup or device migration.

## Reproduce the two leases

1. Use the [foreground renderer build](foreground-5cb4094.md) from `5cb409498b30ef511a7f9c7e784caa4b6e3acf43`. The APK was not rebuilt. Require SHA-256 `8a3b9c3f233c54575b0cbc86378dcfcb47479fd4474a3f6ca158d0bcb98325cf` before copying, installing and reinstalling. The evidence checkout was `3899f6b11d4eaaa43a786ce61dd6e05d19620b55`, with no changes to `app/src` since the build. Follow [APK inspection](APK-CHECK.md) with the four ABIs and three notice hashes from the renderer pins, as on [API 36](storage-api36.md). Build the [K02 fixture](../k02/backup/README.md#offline-build-for-the-api-36-fixture) offline with JDK 17, Gradle 9.6.1 and build-tools 36.0.0. Inspect both manifests. Check the [recorded digests](storage-api26.txt), including the revision 1 `system-images;android-26;default;x86_64` image.
2. Follow [test isolation](../test-isolation.md) and the [API 26 foreground launch](foreground-api26.md#manual-rerun) twice. Use independent scratch copies of [W01 replay](../w01/stale-send/replay.sh), fresh named AVDs, private Android homes, private user/mount/PID/network namespaces, procfs and temporary directories. Keep its ownership, boot, route, single-device, clean package and teardown checks. Set the timeout to 1,500 seconds with 20 seconds of kill grace. Use `adb -L tcp:20738 --one-device NONE nodaemon server` with USB disabled. Verify the owned loopback listener, empty initial device list, then only the named emulator, no forwards or reverses and no installed Kelpi packages. The identical serials below belong to different namespaces.
3. For **offline**, omit the VM build, SSH, provisioning, fixture services and reverse mapping entirely. Use Android Settings to enable **Airplane mode** before the backup control or product check. Require Wi-Fi disabled, cellular data disconnected and no active network. For **authenticated**, start the fresh W01 QEMU guest with journal access for `w01`, but replace `stale-send start` with `hc run --bg sh`. Use the serial-console RSA host key, a separate Ed25519 provisioning key and direct reverse only in this lease. Do not install a forced command or start Pi.
4. Use the replay's emulator flags and target every operation explicitly. Check `emu avd name`, SDK, ABI and fingerprint against the assigned lease. Unlock with `a shell input keyevent 82` and set `a shell wm density 280`. Appium was unavailable. Use targeted ADB and live platform UIAutomator selectors. For the [W01 helpers](../w01/stale-send/ui.py), parse only the hierarchy element of `a exec-out uiautomator dump /dev/tty` in memory. Parsing the entire output failed because text preceded the XML. Do not retain UI dumps.

```sh
emulator -avd "$name" -port 5690 -wipe-data -no-window -no-audio \
  -no-boot-anim -no-snapshot -gpu swiftshader_indirect -no-metrics
a() { adb -H 127.0.0.1 -P 20738 -s emulator-5690 "$@"; }
p=jp.ydog.kelpi
f=$p.k02backup
launch() {
  a shell am start -W -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER -n "$p/.MainActivity"
}
```

## Offline control before the ordinary install

Follow the [K02 check](../k02/backup/README.md#check) with one fresh 32-character lowercase hex nonce for all three instrumentation phases. Repeat network checks after each reboot, before save, around backup and restore and after the last scan. Check the namespace links and routes, empty ADB mappings, `settings get global airplane_mode_on`, `dumpsys wifi`, `dumpsys telephony.registry` and `dumpsys connectivity`. No account, external network or SSH service is needed.

1. Select `android/com.android.internal.backup.LocalTransport` with `bmgr transport`. Require its star in `bmgr list transports`. Run `bmgr enable true` and check `bmgr enabled`. Install the fixture, require `SEED_PASS`, then run `a shell bmgr backupnow "$f"`. Require both package and overall success. Set `restore_token` to the single `Local disk image` token from `bmgr list sets` (here `1`).
2. **Android 8 difference:** `bmgr autorestore false` printed usage and left auto-restore enabled. An immediate reboot after the settings write lost the change. Use the sequence below, then wait for boot completion, unlock and recheck the device, isolation, transport, set and enabled state. Require **Auto-restore is disabled** in `dumpsys backup` before either reinstall. Do not infer it from the setting alone.

   ```sh
   a shell settings put secure backup_auto_restore 0
   sleep 8
   a shell settings get secure backup_auto_restore  # require 0
   a shell sync
   a reboot
   ```

3. Uninstall without keeping data and reinstall the same fixture. Require `FRESH_PASS` before `a shell bmgr restore "$restore_token" "$f"`. Require one package, the fixture update and status 0. Require `RESTORE_PASS` from `verify`. Check instrumentation code `-1` for each phase. The [fixture](../k02/backup/src/main/kotlin/jp/ydog/kelpi/k02backup/BackupFixture.kt) checks that the exact positive nonce returned and both the negative canary and stored profile stayed absent. Without this control, stop short of any exclusion claim.

## Import and inspect in each lease

Install the ordinary APK with `a install app-debug.apk`. Run `launch` and require **SSH setup**. Enter `w01@127.0.0.1:22222` and the host public key. Offline, use a throwaway RSA host identity with no listener. Compare the displayed fingerprint to `ssh-keygen -lf server.pub` before checking the verification box.

For logs, apply the [K02 continuity requirements](../k02/backup/README.md#check) before generating or staging the client key. This image's logcat help lacked the API 36 UID selector. An on-device preflight counted `chatty` lines in main, system and crash, including `identical` or `expire` indicators offline. This was not a key scan or proof of loss for a particular UID. No continuous collector with verified boundaries ran. Do not treat a filtered prefix, a buffer dump or zero matches as a pass.

Generate a different unencrypted 2048-bit RSA PKCS#8 PEM with `openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out key.pem` under umask 077. Derive `imported.pub` with `ssh-keygen -y -f key.pem`. Stage only in the disposable guest. Use the [one-off on-device filter](storage-api26-scan.go.txt) from this run (formatted for reading). Copy it to scratch as `scan.go` and build on Linux x86_64 with Go 1.27.4.

```sh
CGO_ENABLED=0 go build -o scan scan.go
a push scan /data/local/tmp/scan
a shell -T 'umask 077; set -C; cat > /data/local/tmp/ref' < key.pem
a shell ls -l /data/local/tmp/ref  # require shell owner and -rw-------
a shell "run-as $p sh -c 'test ! -r /data/local/tmp/ref'"
a push key.pem /sdcard/Download/yHyS1k.pem
a shell /data/local/tmp/scan /sdcard/Download/yHyS1k.pem
scan() {
  a shell 'set -o pipefail; run-as jp.ydog.kelpi find . -type f | wc -l &&
    run-as jp.ydog.kelpi tar cf - . | /data/local/tmp/scan'
}
```

Require a shell-owned reference at mode 0600 and unreadable to the app. Use the shell builtin for the readability check: bare `run-as ... test` failed to execute in the authenticated lease. The original run used `adb push` followed by `chmod 600` and verified only the final permissions. That check does not establish whether the reference was private between those steps or whether Kelpi ever accessed it. The revised rerun procedure creates it with restricted permissions from the start. Require positive PEM, base64 and DER hits before relying on scans. The filter compares full PEM, DER, unwrapped base64, PEM delimiters, body lines of at least 32 bytes and successive 32-byte DER blocks from offset 384. It does not independently cover every possible prefix or alignment. Check pipe success, matching file totals and zero hits at each snapshot. The separate key count refers to files under `saved-ssh-keys-v1`, not Android Keystore entries. Raw app files stay on Android.

Choose **Import private key → Show roots → Downloads**. Require exactly one enabled visible row with the staged filename. Tap once. Compare the key under **Install this public key on the host** with the derived public key. Remove the Downloads file, verify absence and scan before saving. Only on the SSH guest, authorize that public key without options and check for zero prior RSA accepts.

Tap **Save & Connect**. Expect **Connection failed** offline and **Connected** with `t1` on the authenticated lease. Scan, force-stop with `a shell am force-stop "$p"`, check that `pidof` finds no process, scan again and cold-launch. Require **Saved host**, the same endpoint and fingerprint, **Disconnected** and one profile under `no_backup/host-profiles-v1`. Scan again.

- **Authenticated:** Compare the guest SSH journal's RSA accepts and namespace `ss -Htnp state established '( dport = :22222 )'` before save, after save, after cold launch and after **Connect**. Exclude provisioning. Require a new connection and new accepts for the same imported fingerprint without re-entry, **Connected** and `t1`. Scan after reconnect and after **Disconnect**.
- **Offline:** Require **Backup is not allowed** for the package from `a shell bmgr backupnow "$p"`, even if overall success is reported. Recheck auto-restore, uninstall without keeping data and reinstall the identical APK. Launch and require empty **SSH setup** and no profile or key files or marker hits. Force-stop, recheck transport and set, then run `a shell bmgr restore "$restore_token" "$p"`. Require zero packages and status 0. Scan before launching and repeat the UI and file checks after launch.

## Cleanup

Revoke the imported authorization and exit the guest shell. Remove the owned reverse, staged inputs and filter. Uninstall only the packages installed in that lease. Check package and mapping lists. Exit through the replay trap to stop the emulator, VM where applicable and ADB. Verify no remaining namespace processes or TCP listeners and remove the owned scratch, including AVDs, guest disk, disposable keys and fixture build outputs. Both leases exited 0. No app or device logs, UI captures or private material are included here.
