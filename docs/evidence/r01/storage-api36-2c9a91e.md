# R01: candidate key storage on API 36

The offline storage and LocalTransport checks passed for the observations below on 2026-12-25 UTC. **Log disclosure is not verified.** No continuous log collector was established before key generation, so no negative log result is claimed. This run does not complete K02, R01, or release acceptance. It did not test SSH authentication or a real host.

## Artifact and isolation

- Tested the [ordinary debug APK from the rotation check](saved-host-key-rotation-2c9a91e.md), built at `2c9a91ea66495d5f3d13e329e21f07b28b1b1061`. SHA-256 `d3a96599644d5e58696c1c2b608e27f98cc4ddb953181ed2f94dc6f3adfa715c` matched before installation and reinstallation. The APK was not rebuilt. The evidence worktree was clean at `1e05ca9e4f5571848f2bfa64babdab349502dd6e` before this report.
- `check-apk.py` passed ordinary inspection with SDK build-tools 36.0.0. AAPT identified `jp.ydog.kelpi` version `0.3.0`, code 3, and launcher `.MainActivity`. The earlier [candidate rotation report](saved-host-key-rotation-2c9a91e.md) records the product-renderer inspection. This run did not repeat that comparison.
- Built the [K02 fixture](../k02/backup/README.md) offline in scratch from this worktree, using JDK 17, Gradle 9.6.1, SDK build-tools 36.0.0, and a per-process custom Git hooks path. Fixture SHA-256 was `b3acb183e0fb0e685d4a50c3f6fcf36e8557a116e67d80fb2293d55ac5ff7709`. AAPT identified `jp.ydog.kelpi.k02backup`, `.BackupFixture` targeting that package, and `allowBackup=true`. The fixture's copied `HostProfileStore.kt` had no diff from candidate `2c9a91e`.
- Linux x86_64, emulator 37.3.9.0, ADB 1.0.41 version 37.0.0-14910828. The fresh guest used `system-images;android-36;default;x86_64` revision 2, `system.img` SHA-256 `e4a0d85f11c5996ff3eded87800ac55a441829fb193502841ea128af82027d86`. The guest reported API 36, `x86_64`, and fingerprint `Android/sdk_phone64_x86_64/emu64x:16/BE2A.250530.026.D1/13818094:userdebug/test-keys`.
- Used `unshare -Urmnpf --propagation private --kill-child --mount-proc` with a private tmpfs, Android home, AVD, and ADB server. The namespace had only loopback and no IPv4 or IPv6 routes. The loopback listener on port 20738 belonged to the launched `adb -L tcp:20738 --one-device NONE nodaemon server`. The only device was `emulator-5690`; `adb emu avd name` returned `R01Candidate36New`. Before installation there were no Kelpi packages, ADB forwards, or reverses. Each device command targeted that serial and server.
- Launched the emulator with `-port 5690 -wipe-data -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -no-metrics`. Disabled guest Wi-Fi and data and used `cmd connectivity airplane-mode enable`. Before the fixture, before and after the ordinary backup, and after the final restore, Wi-Fi was disabled, airplane mode was 1, and Android reported `Active default network: none`. Telephony reported `mDataConnectionState=-1`. The namespace still had no routes or ADB mappings at those checks. No account, SSH service, or remote connection was used.

## Positive restore control

Selected `com.android.localtransport/.LocalTransport`, confirmed it was active, and enabled Backup Manager. The fixture used one fresh 32-character hex nonce for all phases.

1. `am instrument -w -r -e phase seed -e nonce <nonce> jp.ydog.kelpi.k02backup/.BackupFixture` returned `SEED_PASS` and instrumentation code `-1`. `bmgr backupnow jp.ydog.kelpi.k02backup` reported package and overall success. `bmgr list sets` showed `1 : Local disk image`.
2. `bmgr autorestore false` followed by `dumpsys backup` reported `Auto-restore is disabled`. After uninstall and reinstall, the fixture returned `FRESH_PASS` and code `-1`.
3. `bmgr restore 1 jp.ydog.kelpi.k02backup` reported one package and `restoreFinished: 0`. The `verify` phase returned `RESTORE_PASS` and code `-1`. The fixture requires the positive files canary to return and its no-backup canary and stored profile to remain absent.

## Ordinary app

Installed the candidate APK in the same lease. Package flags included `DEBUGGABLE` and did not include `ALLOW_BACKUP`. Appium was unavailable, so the run used targeted ADB input and live platform UIAutomator hierarchy queries. No UI hierarchy or screenshot was retained.

Generated a fresh RSA host identity and a separate unencrypted 2048-bit RSA PKCS#8 PEM client key. No host trusted the client key. Entered `w01@127.0.0.1:22222` and the synthetic host public key in the ordinary launcher. The displayed host fingerprint matched `ssh-keygen -lf` before confirmation. Used **Import private key** and selected **Downloads** in the platform picker. Exactly one enabled row named `Candidate36.pem` was selected once. The displayed client public key matched `ssh-keygen -y` from the imported key. The staged Downloads copy was removed before **Save & Connect**. The app showed **Saved host** and **Connection failed**, as expected without an SSH service.

After `am force-stop jp.ydog.kelpi`, `pidof` returned no process. A MAIN/LAUNCHER start showed **Saved host**, the same host address and fingerprint, and **Disconnected**. The cold-reopen assertion did not check the port. This establishes profile display after a cold reopen, not that the imported credential can authenticate.

`bmgr backupnow jp.ydog.kelpi` reported `Backup is not allowed`, while its overall result was success. Auto-restore was still disabled. Uninstalled without keeping data and installed the identical APK. A cold launcher start showed **SSH setup**. With the app stopped, the same active LocalTransport and restore set remained available. `bmgr restore 1 jp.ydog.kelpi` reported zero packages and status 0. A subsequent cold start again showed **SSH setup**.

## Scoped file and log observations

Used the existing [on-device filter](storage-api26-scan.go.txt), built as a static Linux x86_64 binary with Go 1.27.4. The reference PEM was created at `/data/local/tmp/ref` with shell ownership and mode 0600. A `run-as` readability check confirmed that the app could not read it. Before import, the filter's positive checks against the staged PEM, unwrapped base64, and DER matched 28, 26, and 27 markers respectively, out of 56. The PEM, DER, base64, delimiters, long PEM lines, and selected 32-byte DER samples were searched as described in the filter.

Each snapshot piped `run-as jp.ydog.kelpi tar cf - .` directly to the on-device filter with `pipefail`. No raw app file was exported. Separate `run-as find` file counts matched the filter totals.

| Snapshot | Files | Profiles | Separate key files | Marker hits |
| --- | ---: | ---: | ---: | ---: |
| After save | 2 | 1 | 0 | 0 |
| After cold reopen | 2 | 1 | 0 | 0 |
| After reinstall and launcher start | 0 | 0 | 0 | 0 |
| After explicit restore, before launcher | 0 | 0 | 0 | 0 |
| After explicit restore and launcher start | 0 | 0 | 0 | 0 |

The filter requires profiles to be under `no_backup/host-profiles-v1`. The separate-key count refers to files under `saved-ssh-keys-v1`, not Android Keystore entries. These snapshots do not rule out transient files, other encodings, short fragments, or material in memory. They do not inspect Keystore internals.

No continuous log collector ran before the key was generated. The log-continuity and key-marker requirements were therefore **not verified**. No claim is made about log contents or absence of disclosure.

## Teardown and limits

The fixture and ordinary packages were uninstalled. The final package query and ADB forward and reverse lists were empty. The cleanup attempted to remove the staged reference and filter, but did not separately verify their absence before discarding the guest. The emulator and private ADB server stopped. The namespace had no TCP listeners; its final process list included defunct emulator-related processes before namespace exit. A host process and listener check found no matching owned emulator or listeners after exit. The scratch AVD, fixture build, synthetic keys, and logs were removed.

An earlier fixture-only lease had passed its positive control, but is not the control used above. Two other fresh leases stopped during setup: one rejected an airplane-mode broadcast, and one lacked `openssl` on `PATH`. Neither reached a product check. The successful lease used `cmd connectivity airplane-mode enable` and a pinned local OpenSSL executable.

This is an API 36 emulator and local-transport result for this debug APK. It does not establish log safety, fresh SSH authentication, API 26 behavior, release-signed behavior, cloud backup, device migration, hardware protection, or physical-device behavior. Real-host import and reauthentication remain unrun.
