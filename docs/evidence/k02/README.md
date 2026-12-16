# K02 storage candidate

This candidate is not wired into the app. It does not complete K02.

`HostProfileStore` stores each profile in `noBackupFilesDir` using AES-GCM with a key in Android Keystore. Each record is bound to its UUID as authenticated data. A checked staged write replaces the committed ciphertext by atomic rename. Legacy `AtomicFile` backups remain readable. A missing Keystore key does not cause existing ciphertext to be replaced with data encrypted under a new key. Deleting a profile permits recovery from an unreadable profile. Android app data is not a defense against a compromised app process or device.

`HostProfile` takes private key bytes and an explicitly trusted host-key blob. It does not establish trust. The caller must pass the saved blob to the SDK's host-key store with unknown keys rejected. The profile's comparison method is not a substitute for configuring the SSH transport. The caller must avoid logging key bytes and clear its own copies when practical. The store does not support passwords.

## SDK boundary

At herdr-kt commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`, `SshCredentials.KeyFiles` supplies paths, and `SshExecTransport.addCredentials` passes each path to JSch `addIdentity`. The SDK has no private-key byte-array credential API. A named temporary private-key file can survive process death, so this candidate does not use one. An unlinked file opened via `/proc/self/fd` could avoid a durable filename, but its behavior with the exact Android SDK handshake has not been tested. Do not use it until that test passes. The alternative is an upstream in-memory credential API whose complete Android handshake is verified. Neither option is claimed to pass K02 here.

## Verification and remaining checks

The [storage failure probe](storage-failures.md) records the Android emulator checks, their limits, and commands to rerun them without the SDK. The [encrypted KeyFiles probe](encrypted/README.md) records a separate API 36 handshake with the pinned SDK. It does not test this store or production credential provisioning. The [Android-generated key probe](android-generated/README.md) records a separate trusted handshake and its limits.

The [saved connection boundary probe](saved-connection/README.md) builds an unpublished herdr-kt commit and reopens a stored profile after force-stop. It checks trusted and rotated host keys on a private API 36 emulator. This is not evidence for the production-pinned SDK, a physical device, or backup and restore.

The profile directory is under `Context.noBackupFilesDir`, Android's location excluded from automatic backup. The first release has no app-data backup feature, so the production manifest disables backup and supplies exclude-all rules for cloud backup and device transfer, including credential- and device-protected storage and app-specific external storage. This also excludes settings and drafts. Keep credentials and staging in `noBackupFilesDir`; manifest rules are an additional precaution, not a substitute.

Offline debug and unsigned release builds were inspected with Android build-tools 36.0.0 `aapt dump xmltree`. Both packaged manifests set `allowBackup` to false and reference the legacy and extraction rule resources. The packaged rules exclude all nine standard domains for legacy backup and for each extraction mode. This inspection does not establish actual backup behavior on any device. Android 12 and later device-transfer behavior can vary by manufacturer even when `allowBackup` is false, so the explicit extraction rules matter. See [Android Auto Backup documentation](https://developer.android.com/identity/data/autobackup).

The separate [synthetic API 36 backup fixture](backup/README.md) opts in to backup as a positive control. Its reported restore and absent no-backup controls have unresolved verification limits and do not establish production backup behavior.

Before release, test save and load across an app process restart on Android, a changed key against the real SDK using the restored pin, ciphertext tampering, missing Keystore key, interrupted writes and recovery, and backup exclusion. Check logs and app storage for synthetic private-key material through the complete connection and failure paths. Verify the selected SDK credential path on Android, including abrupt process termination. S05 and K03 own integration and setup.
