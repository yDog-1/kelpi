# RSA PKCS#8 decoding on API 26

The saved SSH overlay at `cc562e9e6ead5449b3bfece5b5e2107f105ed028` saved a synthetic profile on API 26, then reported `CREDENTIAL_UNAVAILABLE` when reopening it. The loopback SSH fixture did not accept a key. A separate instrumented build reached PEM and Base64 decoding but reported `parse.non-crt`: Android's default RSA `KeyFactory` returned a private key without the `RSAPrivateCrtKey` interface for valid PKCS#8 input. The failure occurred before encryption or file creation. The same baseline overlay passed on API 36. On API 26, a diagnostic build with the explicit decoder restored CRT validation and passed the saved-connection checks while still targeting API 36.

`SshKey.parsePrivatePem` now decodes `PrivateKeyInfo` with an explicit, unregistered Bouncy Castle 1.87 provider. The parser still requires an `RSAPrivateCrtKey`, runs the same CRT validity checks, and clears its temporary byte arrays. Invalid keys still raise `IllegalArgumentException`. The change adds no plaintext file and does not change the SDK pin, SSH host trust, or encrypted staging.

## Build checks

At app commit `7e32f510b77cbb6fb88ff0719833d7550286eeb9`, `:app:testDebugUnitTest`, `ktlintCheck`, `:app:verifyAndroidArtifact`, `:app:verifySavedSshCrypto`, and `:app:assembleDebug` passed. The unit tests imported an independently generated synthetic RSA key and rejected EC and non-CRT RSA PKCS#8 keys. The [K01 JVM probe](../k01/README.md) passed `compileKotlin` against the pinned local SDK after its source path was narrowed to the keys package. Its old source path also picked up Android-only code. The [K01 Android probe](../k01/android/README.md) passed `verifyAndroidArtifact` and `assembleDebug` with the copied source and Bouncy Castle 1.87. The original K01 handshakes used the earlier decoder and were not rerun. A scratch copy of the K03 setup sources at `f3dd986` also passed `:app:compileDebugKotlin` with the new parser and unchanged call sites.

## Saved SSH overlay

The production-path overlay from verifier commit `606d15a547a3174c573288972490bf174a4d45bc` built the exact app commit above. It resolved the herdr-kt Android AAR pinned to commit `d1cf92ff2b9772fce7d30c1bd3422b0246be2e44` with publication digest `8d27dd6085c2ff9f1dbe770d49d2857e88bac88236b4bb79a3cb8bd39412e8b0`. The overlay APK SHA-256 was `78add5d3666098f0131c243f0e3cf3fe8062715f72c46e3d14916fb4825ea8b8`. The packaged minimum and target were API 26 and API 36.

The exact overlay passed on a private API 36 x86-64 emulator. The runner saved a synthetic profile, force-stopped the app, reopened the saved connection, and listed the fixture terminal. It rejected a changed host key without executing a new command. It also checked that the live stage held one encrypted PEM, that the stage was empty after the attempts, and that app data and logs did not contain the test key.

The exact overlay did not reach instrumentation on API 26. ADB disconnected during APK installation on the private emulator. The install also failed with streaming disabled. The earlier API 26 diagnostic run is evidence for the decoder change, not a passing run of this exact APK.

The emulator checks used synthetic keys and a loopback SSH fixture. They do not prove cancellation latency, memory erasure, forced-death cleanup during a handshake, backup exclusion, or physical-device behavior.
