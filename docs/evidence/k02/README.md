# K02 storage candidate

This candidate is not wired into the app. It does not complete K02.

`HostProfileStore` stores each profile in `noBackupFilesDir` using AES-GCM with a key in Android Keystore. Each record is bound to its UUID as authenticated data. A checked staged write replaces the committed ciphertext by atomic rename. Legacy `AtomicFile` backups remain readable. A missing Keystore key does not cause existing ciphertext to be replaced with data encrypted under a new key. Deleting a profile permits recovery from an unreadable profile. Android app data is not a defense against a compromised app process or device.

`HostProfile` takes private key bytes and an explicitly trusted host-key blob. It does not establish trust. The caller must pass the saved blob to the SDK's host-key store with unknown keys rejected. The profile's comparison method is not a substitute for configuring the SSH transport. The caller must avoid logging key bytes and clear its own copies when practical. The store does not support passwords.

## SDK boundary

At herdr-kt commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44`, `SshCredentials.KeyFiles` supplies paths, and `SshExecTransport.addCredentials` passes each path to JSch `addIdentity`. The SDK has no private-key byte-array credential API. A named temporary private-key file can survive process death, so this candidate does not use one. An unlinked file opened via `/proc/self/fd` could avoid a durable filename, but its behavior with the exact Android SDK handshake has not been tested. Do not use it until that test passes. The alternative is an upstream in-memory credential API whose complete Android handshake is verified. Neither option is claimed to pass K02 here.

## Verification and remaining checks

The [storage failure probe](storage-failures.md) records the Android emulator checks, their limits, and commands to rerun them without the SDK. The [encrypted KeyFiles probe](encrypted/README.md) records a separate API 36 handshake with the pinned SDK. It does not test this store or production credential provisioning. The [Android-generated key probe](android-generated/README.md) records a separate trusted handshake and its limits.

An independent emulator probe using unpublished herdr-kt commit `90bac349` reported `K02_SAVE_PASS`, `K02_TRUSTED_PASS`, `K02_CHANGED_PASS`, and `K02_LOG_AND_APP_DATA_SCAN_PASS` after force-stopping the probe between phases. This is not evidence for the pinned SDK, a physical device, or backup and restore. The probe was run from a disposable workspace and is not part of this candidate.

The profile directory is under `Context.noBackupFilesDir`, Android's location excluded from automatic backup. A [synthetic API 36 backup run](backup/README.md) reported a positive restore and absent no-backup controls, but its guard and cleanup have unresolved verification limits. Do not treat it as conclusive backup exclusion evidence. The app manifest configures neither `fullBackupContent` nor `dataExtractionRules`, and does not override `allowBackup`. Check the final merged manifest and SDK integration when adopting this store; do not infer that unrelated app data is excluded.

Before release, test save and load across an app process restart on Android, a changed key against the real SDK using the restored pin, ciphertext tampering, missing Keystore key, interrupted writes and recovery, and backup exclusion. Check logs and app storage for synthetic private-key material through the complete connection and failure paths. Verify the selected SDK credential path on Android, including abrupt process termination. S05 and K03 own integration and setup.
