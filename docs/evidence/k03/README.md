# K03 setup form evidence

This packet originally covered an internal setup form and validated input boundary only. The ordinary launcher now wires setup to saved host storage and connection. The historical checks below do not establish the integrated add, connect, and restart flow. See the [roadmap](../../roadmap.md) for current milestone status.

Supply one OpenSSH RSA host public key line (`ssh-rsa`, 2048–8192 bits) from a trusted source. A comment and a final LF or CRLF are optional. The setup form accepts RSA only, the host key format used by the [A02 fixture](../a02/README.md) with RSA SHA-2 signatures. It does not accept ECDSA or Ed25519 host keys. The `ssh-rsa` public key format does not require enabling legacy SHA-1 signatures. Enter a bare hostname or IP address and a separate port, then confirm the displayed SHA-256 fingerprint for that endpoint. There is no trust on first use or automatic pin refresh.

Generate a private key or import an unencrypted PKCS#8 PEM RSA key up to 16 KiB. The form keeps the current key if you cancel the document picker or the replacement fails. The form itself does not persist the key and cannot guarantee zeroization of all JVM copies. Android document providers may not respond to cancellation while blocked. Use **Copy public key** to copy the complete line for the host's `authorized_keys` file.

The typed handoff owns the in-memory credential. The historical packet did not verify credential storage, errors, or connection lifecycle.

At the implementation head, `./gradlew ktlintCheck :app:testDebugUnitTest :app:assembleDebug --offline` passed using JDK 17, Android SDK 36, the validated pinned local SDK publication, and a Nix-patched AAPT2 override. The unit tests cover malformed and mismatched host keys, endpoint validation, and confirmation reset. These checks do not establish Android UI behavior, SSH authentication, storage, or restart behavior. No device or private endpoint was used for this packet.
