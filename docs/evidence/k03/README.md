# K03 setup form, partial implementation

This packet adds an internal setup form and validated input boundary only. It is not connected to the ordinary launcher, storage, or SSH transport. K03 remains open until the K02 saved SSH opener and renderer are validated and the add, connect, and restart flow is exercised.

Supply one OpenSSH RSA host public key line (`ssh-rsa`, 2048–8192 bits) from a trusted source. A comment and a final LF or CRLF are optional. The setup form accepts RSA only, the host key format used by the [A02 fixture](../a02/README.md) with RSA SHA-2 signatures. It does not accept ECDSA or Ed25519 host keys. The `ssh-rsa` public key format does not require enabling legacy SHA-1 signatures. Enter a bare hostname or IP address and a separate port, then confirm the displayed SHA-256 fingerprint for that endpoint. There is no trust on first use or automatic pin refresh.

Generate a private key or import an unencrypted PKCS#8 PEM RSA key up to 16 KiB. The form keeps the current key if you cancel the document picker or the replacement fails. It does not persist the key and cannot guarantee zeroization of all JVM copies. Android document providers may not respond to cancellation while blocked. Use **Copy public key** to copy the complete line for the host's `authorized_keys` file.

The typed handoff owns the in-memory credential. The eventual integration must handle its lifetime, secure storage, errors, and connection lifecycle. The optional Core terminal ID is deferred until the connection interface needs it.

At the implementation head, `./gradlew ktlintCheck :app:testDebugUnitTest :app:assembleDebug --offline` passed using JDK 17, Android SDK 36, the validated pinned local SDK publication, and a Nix-patched AAPT2 override. The unit tests cover malformed and mismatched host keys, endpoint validation, and confirmation reset. These checks do not establish Android UI behavior, SSH authentication, storage, or restart behavior. No device or private endpoint was used for this packet.
