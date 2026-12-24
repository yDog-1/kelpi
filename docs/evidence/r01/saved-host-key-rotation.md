# Saved SSH host key rotation check

## Result

Passed the focused saved-host key rotation check on 2026-12-24 UTC. The check used the ordinary Android launcher and a disposable Core shell. It did not test Pi chat, terminal rendering, a physical device, or a production host.

## Artifact and environment

- App commit: `451dbde46cf4a6bcbefb74d2a7b640b49e8bf3d8`.
- Ordinary debug APK: `jp.ydog.kelpi`, version `0.2.0`, version code `2`, launcher `jp.ydog.kelpi/.MainActivity`.
- APK SHA-256: `917bb88fb19930b253ef7cebbd0f41a0b4e209609b9448ee8f7b3fa2013d9feb`.
- Build: `:app:assembleDebug`, with the terminal renderer disabled and a local AAPT2 override. The repository's `check-apk.py` passed. That check has the limits in [Ordinary APK inspection](APK-CHECK.md).
- Android: fresh API 36 x86_64 emulator, build `BE2A.250530.026.D1`, private ADB server on port `15759`, and emulator ports `5612` and `5613`. The server listed only `emulator-5612`.
- Host: x86_64 NixOS, Core `hc` 0.1.23, OpenSSH 10.6p2, and Python 3.14.10. A private XDG runtime held the default Core endpoint. `HC_SOCKET` and `HC_SESSION` were unset.
- SSH: loopback port `22262`, exposed to the emulator through a private ADB reverse mapping. Both server configurations used the same generated client public key in `authorized_keys`. The server keys were separate disposable RSA keys.

## Observations

1. Core started one shell at address `t1`. Kelpi generated a disposable client key through its setup screen. The operator authorized that client key, pinned server key A, and connected. Kelpi listed `t1`.
2. After force-stop and relaunch, **Connect** on the saved profile listed `t1` again. Core reported `t1` as live with shell PID `480166`.
3. After **Disconnect**, the server restarted on the same address and port with key B. The operator independently calculated B's fingerprint from its public key and compared the served key with that public key. Both had fingerprint `SHA256:spNaeYeW4XpNF5WvUd/BiYoL1snItbL/MK9ndJJJ9b8`. A first comparison script selected the wrong field and failed. A corrected comparison of the public key bytes passed.
4. The saved profile retained A's fingerprint, `SHA256:ZXGVGimHGptdlArcMfgjKgU5/zIGoB8bnR0PGP2uy4U`. The connection attempt displayed: "SSH host key changed. Connection blocked. Verify the saved fingerprint through a trusted channel."
5. The B server's verbose log window for that attempt recorded one incoming connection, zero `Accepted publickey` entries, and zero `Starting session` entries. The key scan used to compare the served public key occurred before the attempt window.
6. The server restarted with A. Without editing the profile, **Connect** listed `t1` again. Core still reported `t1` as live with PID `480166`. The A server log recorded two accepted public-key authentications and two session starts during this reconnection.

The check observed the terminal address in the ordinary chat session list. It did not open or render the shell. The B log window supports the stated authentication and session observations; it is not a packet capture.

## Cleanup

The operator disconnected and uninstalled the test app, removed the private ADB reverse mapping, and stopped the owned emulator, ADB server, SSH listener, and Core. Core reported that it stopped. The four assigned ports had no TCP listeners afterward. No process remained with the private scratch path, the shell PID was gone, and the private scratch directory was removed. The raw server logs and disposable keys were not retained.
