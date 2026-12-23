# K02 host profile and credential evidence

The [saved SSH overlay result](saved-connection/production/result-3a0e8e2.md) records a passing run on API 26 and API 36. The overlay called the production storage and SSH code directly. It did not test the ordinary app's setup and connection flow or complete K02.

`HostProfileStore` stores each profile in `noBackupFilesDir` using AES-GCM with a key in Android Keystore. Each record is bound to its UUID as authenticated data. A checked staged write replaces the committed ciphertext by atomic rename. Legacy `AtomicFile` backups remain readable. A missing Keystore key does not cause existing ciphertext to be replaced with data encrypted under a new key. Deleting a profile permits recovery from an unreadable profile. Android app data is not a defense against a compromised app process or device.

`HostProfile` takes private key bytes and an explicitly trusted host-key blob. It does not establish trust. The caller must pass the saved blob to the SDK's host-key store with unknown keys rejected. The profile's comparison method is not a substitute for configuring the SSH transport. The caller must avoid logging key bytes and clear its own copies when practical. The store does not support passwords.

## SDK boundary

The historical [app SDK patch](ssh-open-liveness.md) added `SshCredentials.ScopedKeyFiles` to herdr-kt commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`. At that revision, `SavedHostSsh` used that callback to supply an encrypted PKCS#8 file and an in-memory passphrase to the SDK. That tested path did not require a plaintext private-key file. At that revision, `EncryptedSshKey` staged the ciphertext in `noBackupFilesDir` and tried to remove it when the callback exited. A force-stop could leave ciphertext behind. The next process swept files that matched the staging format before creating a new stage. Current `SavedHostSsh` uses an SDK `SshCredentialProvider` and `SshCredentialLease`; see [`SavedHostSsh.kt`](../../../app/src/main/kotlin/jp/ydog/kelpi/hoststorage/SavedHostSsh.kt) and [`EncryptedSshKey.kt`](../../../app/src/main/kotlin/jp/ydog/kelpi/hoststorage/EncryptedSshKey.kt) for the current implementation.

## Verification and remaining checks

The [storage failure probe](storage-failures.md) records the Android emulator checks, their limits, and commands to rerun them without the SDK. The [encrypted KeyFiles probe](encrypted/README.md) records a separate API 36 handshake with the pinned SDK. It does not test this store or production credential provisioning. The [Android-generated key probe](android-generated/README.md) records a separate trusted handshake and its limits.

The [original saved connection probe](saved-connection/README.md) used an unpublished herdr-kt commit. For the patched app SDK, use the [app-source overlay](saved-connection/production/README.md). Its passing run checked restart, trusted and changed host keys, caller cancellation, deadline expiry, and removal of a probe-seeded encrypted orphan. The run scanned for the synthetic key in app data and logs. It did not test the merged tree, a physical device, or backup and restore.

The profile directory is under `Context.noBackupFilesDir`, Android's location excluded from automatic backup. The first release has no app-data backup feature, so the production manifest disables backup and supplies exclude-all rules for cloud backup and device transfer, including credential- and device-protected storage and app-specific external storage. This also excludes settings and drafts. Keep credentials and staging in `noBackupFilesDir`; manifest rules are an additional precaution, not a substitute.

Offline debug and unsigned release builds were inspected with Android build-tools 36.0.0 `aapt dump xmltree`. Both packaged manifests set `allowBackup` to false and reference the legacy and extraction rule resources. The packaged rules exclude all nine standard domains for legacy backup and for each extraction mode. This inspection does not establish actual backup behavior on any device. Android 12 and later device-transfer behavior can vary by manufacturer even when `allowBackup` is false, so the explicit extraction rules matter. See [Android Auto Backup documentation](https://developer.android.com/identity/data/autobackup).

The separate [synthetic API 36 backup fixture](backup/README.md) opts in to backup as a positive control. Its reported restore and absent no-backup controls have unresolved verification limits and do not establish production backup behavior.

Before release, check restart and changed-key rejection through the ordinary app. Verify backup and restore on supported devices. The overlay's point-in-time scans and seeded orphan check do not cover every connection failure or abrupt process termination during a live handshake. See K03 and the roadmap for setup and wiring status. R01 owns first-release verification.
