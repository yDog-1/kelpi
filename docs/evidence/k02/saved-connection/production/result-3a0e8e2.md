# Saved SSH overlay result at `3a0e8e2`

The same debug overlay APK passed on separate private API 26 and API 36 emulators. The run used synthetic RSA credentials and a loopback SSH fixture. It exercised `HostProfileStore`, `SavedHostSsh`, and the pinned, patched Android AAR directly. It did not drive the ordinary app.

| Input | Recorded value |
| --- | --- |
| App source commit | `3a0e8e28e5f48f37ee97354c3c83f3c11f30962c` |
| SDK base commit | `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44` |
| SDK patch SHA-256 | `249a73352f494114e6ebb454ba3d159b6780e743d85760380fe4df3f50b2bf79` |
| SDK publication SHA-256 | `81f7cd6e3ef6f7e3b0ebd59ff36cfd6c3d4d698a2d9952c403763886994f480f` |
| Overlay APK SHA-256 | `afbc1757ff0d350df4b5610a011a1e900c9a0a25c93b2893c57d43f1582e6a7a` |
| Packaged Android SDK levels | Minimum API 26, target API 36 |
| Emulator | Android Emulator 37.3.9.0, build 16863232 |
| System images | x86_64 API 26 and API 36. The API 36 configuration names Google APIs. |

The build receipt records the app commit, SDK base, patch digest, publication digest, and APK digest listed above. The build log records successful publication validation, `:app:verifyAndroidArtifact`, `:app:verifySavedSshCrypto`, and `:app:assembleDebug`. The supplied APK and the SDK patch match the recorded digests. The receipt does not record an overlay commit. The supplied copies of the instrumentation, build script, and runner match `c972d1f919cf2b7750402fc1f107456b5a31b597` byte for byte, but the receipt does not bind that revision to the APK. The API 26 image revision is unrecorded.

## Checks that passed on both API levels

- The probe saved the profile, force-stopped the app, reopened the connection, and listed a fixture terminal. After the fixture rotated its host key at the same endpoint, the saved opener returned `HOST_KEY_CHANGED` without issuing another fixture command.
- In separate pre-banner checks, the caller cancelled one open and the default deadline ended another with `OPEN_TIMEOUT`. The peer observed client EOF or reset in both cases while instrumentation was still alive. The runner checked that the key stage was empty before and after each open.
- The probe used `EncryptedSshKey.withKeyFiles` to create an encrypted staging file without starting a handshake. The file survived a force-stop. The next process removed it and still rejected the rotated key.
- The runner found none of the synthetic private-key markers in the staged file, final app data, or logcat. The run reported removal of the probe package, reverse mappings, fixture directory, and TCP listeners.

Both per-API exit files and the overall exit file reported `0`. The peer-test log also records four passing cases, including rejection when the socket stays open or closes before cancellation.

## Limits

The result applies to `3a0e8e2`, not the tree that combines it with `5212c01`. The overlay does not exercise `SavedHostOwner`, setup UI, the ordinary app's foreground connection flow, or a physical device. The scan does not establish memory erasure or backup exclusion. The seeded orphan check does not simulate process death during a live handshake.

The [older baseline](baseline-cc562e9.md) remains a record of the API 26 credential failure at `cc562e9`. A separate earlier API 36 run of the probe timed out after the cancellation check. Its cause was not confirmed, and it did not pass the full run.

Use the [overlay build and run instructions](README.md) to reproduce the checks.
