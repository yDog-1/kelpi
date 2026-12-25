# R01: imported SSH key and LocalTransport on API 36

**Passed for the paths tested.** OpenSSH accepted the imported key again after a force-stop. In a separate offline run, the profile survived restart but did not return after reinstall or explicit restore. The independent backup control restored its positive canary. The storage snapshots and scoped log records contained no matching private-key markers. See the [sanitized transcript](storage-api36.txt).

These were two fresh leases because the [K02 storage procedure](../k02/backup/README.md) forbids SSH. The offline key was never authorized. The authenticated run used the [relay-free host setup](../../../host/README.md), not the backup guest. Neither run establishes full K02, R01 or release acceptance.

## Artifact and isolation

- Reused the [foreground run's renderer-enabled ordinary debug APK](foreground-5cb4094.md) from `5cb409498b30ef511a7f9c7e784caa4b6e3acf43`, without rebuilding. SHA-256 `8a3b9c3f233c54575b0cbc86378dcfcb47479fd4474a3f6ca158d0bcb98325cf` matched the input, scratch copy and reinstall file. The evidence checkout was `d2afeee492394098f21b25a65192a04104914161`; `app/src` had no diff from the build revision.
- [APK inspection](APK-CHECK.md) passed with `--renderer` for all four ABIs and the three pinned renderer notices. AAPT2 and Android identified `jp.ydog.kelpi` 0.3.0 (3), launcher `jp.ydog.kelpi/.MainActivity`. The manifest disables backup. Package flags included `DEBUGGABLE`, not `ALLOW_BACKUP`.
- Built the [K02 control](../k02/backup/README.md#offline-build-for-the-api-36-fixture) offline from the evidence checkout with JDK 17, Gradle 9.6.1 and SDK build-tools 36.0.0. SHA-256 `732fae4dccc524c5c4358add51726c564b8d601e3a7b043214d5f402e30a8291`. AAPT2 confirmed `jp.ydog.kelpi.k02backup`, `.BackupFixture` targeting that package and `allowBackup=true`.
- Linux x86_64, emulator 37.3.9.0 (16863232), ADB 1.0.41 (37.0.1-15733141). Both used `system-images;android-36;default;x86_64` revision 2, `system.img` SHA-256 `e4a0d85f11c5996ff3eded87800ac55a441829fb193502841ea128af82027d86`. Both guests reported API 36, `x86_64`, `Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys`.

Following [test isolation](../test-isolation.md), each lease used `unshare -Urmnpf --propagation private --kill-child --mount-proc`, private `/tmp`, Android home and AVD data. The network namespaces had only loopback and no external routes. Each had its own `adb -L tcp:20738 --one-device NONE nodaemon server` with USB disabled. The same ports and serial below refer to **different namespaces**.

```sh
emulator -avd "$name" -port 5690 -wipe-data -no-window -no-audio \
  -no-boot-anim -no-snapshot -gpu swiftshader_indirect -no-metrics
a() { adb -H 127.0.0.1 -P 20738 -s emulator-5690 "$@"; }
```

`a devices` listed only `emulator-5690`. `a emu avd name` returned `R01Tf3320disk` or `R01Tf3320auth` as assigned. Checked boot completion, emulator property, empty forward and reverse lists and no Kelpi packages before installation. Appium was unavailable. Used targeted ADB input and live platform `uiautomator dump /dev/tty` selectors, not Appium or its UiAutomator2 driver. No screenshots or hierarchies retained.

## Import and restart

In each ordinary launcher, entered `w01@127.0.0.1:22222` and the lease's RSA host public key. Compared **Host fingerprint** to `ssh-keygen -lf` before checking the verification box. Generated a separate throwaway 2048-bit RSA PKCS#8 PEM per lease. Used **Import private key → Show roots → Downloads** and tapped the single enabled `Tf3320.pem` entry once. Compared the displayed public key to the one derived from the input. Deleted the Downloads copy before **Save & Connect**. No private key went through text input, launch extras or app-private file injection.

| Lease | Host fingerprint | Observation |
| --- | --- | --- |
| Offline | `SHA256:D9jOifF8M4HrcfM9OncVAA30ybECS2j5nZh7OS+VT9M` | No SSH service or mapping. **Connection failed** as expected. After `am force-stop jp.ydog.kelpi`, `pidof` found no process. Cold MAIN/LAUNCHER start showed **Saved host**, the same endpoint and fingerprint, and **Disconnected**. |
| Authenticated | `SHA256:wc5sudTXw4PDj//2i4C9p4SGzrQUG02JhKMiBbMp7Vc` | **Connected** and Core shell `t1` appeared. Force-stop removed PID 2280 and closed the SSH connection. Cold launch started PID 2846 with the same saved identity. Tapping **Connect** without key entry restored **Connected** and `t1`. |

The authenticated lease used a fresh NixOS QEMU disk based on the [W01 guest](../w01/stale-send/guest.nix), with only Core 0.1.23 needed, journal access for `w01` (UID 1000), OpenSSH 10.6p2, no password or keyboard-interactive authentication and no forced command. Verified the host key via the VM serial console. Used a distinct disposable Ed25519 provisioning key to run `hc run --bg sh` and authorize the imported public key. Only this lease used `a reverse --no-rebind tcp:22222 tcp:22222`. The scanner reference was shell-owned mode 0600 and unreadable via `run-as` before connecting.

The SSH journal had zero RSA accepts before save, two after save, still two after cold launch and four after **Connect**. All four matched the imported public fingerprint in the transcript. The established connection changed from source port 53001 to 42213. This proves fresh authentication, not reuse of an open socket. No Pi or chat test ran.

## Offline backup and restore

Disabled Wi-Fi and mobile data and enabled airplane mode. Rechecked `mobile_data=0`, Wi-Fi disabled, no active default network, no ADB mappings and loopback-only isolation through the final check. No account or cloud transport was used.

1. Selected `com.android.localtransport/.LocalTransport` with `bmgr transport`. `bmgr list transports` marked it active. Ran `bmgr enable true` and checked `bmgr enabled`.
2. Used the [fixture instrumentation commands](../k02/backup/README.md#check) with one random 32-character hex nonce for all phases. `seed` passed. `bmgr backupnow jp.ydog.kelpi.k02backup` succeeded for the package and overall. `bmgr list sets` showed only `1 : Local disk image`.
3. Ran `bmgr autorestore false` and verified **Auto-restore is disabled** in `dumpsys backup` before each reinstall. Uninstalled and reinstalled the fixture. `fresh` passed before `bmgr restore 1 jp.ydog.kelpi.k02backup`. One package restored with status 0. `verify` passed: the positive `filesDir` nonce returned, but the `noBackupFilesDir` canary and stored profile did not.
4. After the ordinary restart check, `bmgr backupnow jp.ydog.kelpi` reported **Backup is not allowed** for Kelpi despite overall success. Uninstalled without keeping data and installed the identical APK. The launcher showed empty **SSH setup**, not a saved host. Rechecked LocalTransport and ran `bmgr restore 1 jp.ydog.kelpi` with the app stopped. It reported **0 packages**, status 0. A second cold launch showed empty setup again. Neither check found a stored profile or matching key material.

## What the scans covered

A temporary on-device filter read `run-as jp.ydog.kelpi tar cf - .` through a pipe with `pipefail`. It checked each regular file in memory and counted entries under `host-profiles-v1` and `saved-ssh-keys-v1`. The transcript's `keys` count means files in the latter directory, **not** Android Keystore entries. File totals matched `run-as` enumeration. No raw app files or log records left Android.

- After save and restart, the offline snapshots each had two files, including one profile. The authenticated snapshots while connected, stopped, reconnected and disconnected also had two files, one profile and no separate key file. The profile was under `no_backup/host-profiles-v1`. After offline reinstall the scans found zero files. After explicit restore the only file was under `files/profileInstalled`, not a profile.
- Compared complete PEM, DER, unwrapped base64, PEM delimiters, body lines at least 32 bytes long and consecutive 32-byte DER samples starting at offset 384. Positive checks on staged PEM, base64 and DER matched respectively 28, 26 and 26 of 55 markers offline and 28, 26 and 27 of 56 in the authenticated lease. No marker matched in any app snapshot or individual scanned log record.
- Before generating each imported key, started `logcat -b main -b system -b crash -T 1 --uid=2000,10150,10151,10152,10153 -B` piped to the guest filter. This included the shell and both ordinary install UIDs across reinstall. Sent distinct random `log -t R01` boundary messages, verified the first before generation and sent the last after the final restore checks or disconnect. The filter read complete 28-byte headers and length-delimited payloads through the end marker. Both boundaries appeared once per run, with 3,809 and 2,887 records respectively. No early EOF, malformed lengths, missing trailing NUL, near-limit payload, `chatty` tag, `dropped ` warning, collector error or timeout was observed.

These are point-in-time file checks and a scoped log result. They do not rule out transient files, silent log loss, fragments across records, other encodings, UIDs or buffers. They do not independently verify Keystore internals, hardware protection, cloud backup, device migration, API 26, physical devices or release-signed builds.

## Setup issues and teardown

An initial shell sourced the wrong environment file and exited 126 before starting ADB or Android. Used an explicit relative path in fresh leases. Early boot probes saw offline ADB, missing services and initially no transports. Waited for boot and verified the active transport before backup. A guest socket query lacked netlink permission; it is not evidence of isolation. The offline boundary relied on the private namespace, Android network state and empty mappings.

Removed staged inputs and scanner, uninstalled the owned packages and checked the package and mapping lists were empty. Revoked the imported authorization, stopped `t1`, removed the reverse and quit QEMU. Verified the VM process and listener were gone. Both emulator and ADB supervisors exited 0 with no remaining TCP listeners or visible processes in their network namespaces. Removed the scratch directories, AVDs, VM disk, disposable keys and local fixture build outputs. Retained only this report and sanitized transcript.
