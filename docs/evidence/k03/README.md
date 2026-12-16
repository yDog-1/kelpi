# K03 setup form, partial implementation

This packet adds an internal setup form and validated input boundary only. It is not connected to the ordinary launcher, storage, or SSH transport. K03 remains open until the K02 saved SSH opener and renderer are validated and the add, connect, and restart flow is exercised.

The operator supplies a host public key from a trusted out-of-band source and explicitly confirms the displayed SHA-256 fingerprint. There is no trust on first use or automatic pin refresh. The private key is generated or imported in memory as unencrypted PKCS#8 RSA. The form does not persist it. The existing key implementation bounds imported input to 16 KiB. It cannot guarantee zeroization of all JVM copies.

The typed handoff owns the in-memory credential. The eventual integration must handle its lifetime, secure storage, errors, and connection lifecycle. The optional Core terminal ID is deferred until the connection interface needs it.

At the implementation head, `./gradlew ktlintCheck :app:testDebugUnitTest :app:assembleDebug --offline` passed using JDK 17, Android SDK 36, the validated pinned local SDK publication, and a Nix-patched AAPT2 override. The unit tests cover malformed and mismatched host keys, endpoint validation, and confirmation reset. These checks do not establish Android UI behavior, SSH authentication, storage, or restart behavior. No device or private endpoint was used for this packet.
