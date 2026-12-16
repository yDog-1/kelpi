# Saved SSH baseline at `cc562e9`

| Input | Value |
| --- | --- |
| App commit | `cc562e9e6ead5449b3bfece5b5e2107f105ed028` |
| SDK commit | `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44` |
| SDK publication digest | `8d27dd6085c2ff9f1dbe770d49d2857e88bac88236b4bb79a3cb8bd39412e8b0` |
| Overlay APK SHA-256 | `ffdf8a7d3eec127c34f4e3b97d2a3077e5dd16a2ef3413ca6d688ce2a7169b83` |
| Host | `hc` 0.1.23 and a disposable OpenSSH fixture on loopback |
| Android | Separate private x86-64 emulators, API 36 and API 26 |

The [overlay build](README.md) resolved the Android AAR and passed the app's Bouncy Castle 1.87 checksum check. Both emulator runs used the same APK. No physical device or remote endpoint was used.

API 36 reported:

```text
K02_SAVE_PASS
K02_TRUSTED_PASS
K02_CHANGED_PASS
K02_NO_ADDITIONAL_COMMANDS_PASS
K02_STAGE_PASS
K02_STAGE_SCAN_AND_CLEANUP_PASS
K02_LOG_AND_APP_DATA_SCAN_PASS
```

API 26 reported `K02_SAVE_PASS`, then failed the trusted reopen with `SavedHostOpenException` and reason `CREDENTIAL_UNAVAILABLE`. The fixture did not accept a public key. The runner did not reach rotation or the scans on API 26.

Cancellation is not covered by this runner. Source review reported that a slow-banner loopback test remained blocked for more than 16 seconds after cancellation. The API 36 baseline does not clear that failure or establish K02 acceptance.
