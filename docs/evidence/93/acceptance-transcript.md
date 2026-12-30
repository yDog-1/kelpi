# SSH host-key acceptance transcript (#93)

Sanitized excerpts from the ordinary APK replay reported on [PR #240](https://github.com/yDog-1/kelpi/pull/240#issuecomment-8223449052). The disposable fixture and raw logs were removed after the run. This record retains the UI assertions and server counter output visible during the run, not a packet capture. Public-key material, fingerprints, and private paths are omitted.

- Tested commit: `2433839ff395daf0c41fc17d7946c33f8d51c198` (tree `328c11e332e3964c62674e4ee86a8de00901d2f9`)
- Ordinary debug APK SHA-256: `2ec3e6438a8999fe8c2cf844136bbdc810b29993bba740d024bcc35526d0c3a7`; production-renderer APK check: `PASS`
- API 36 x86_64 emulator, build `BE2A.250530.026.F3`. Two disposable loopback Apache MINA SSHD 2.20.1 endpoints and Core 0.1.23. The fixture counted the SSH `USERAUTH_REQUEST` message, authenticated sessions, and remote Core command starts separately. Ports `22222` and `22223` identify the automatic and manual profiles respectively.

## Default setup: cancel, approve, and reuse after force-stop

The dialog displayed `127.0.0.1:22222`, `ssh-rsa`, and the fingerprint matching the fixture's public key. Cancel returned to setup; the app's no-backup directory was empty. In the fresh setup window covering cancellation and leaving for Android Home, the server event filter matched **0 authentication requests, 0 authenticated sessions, 0 Core commands**. A fresh check was approved after returning to the app.

```text
Visible: Verify SSH host key
Visible: Check host key
… [fresh check and explicit approval]
Visible: Connected
… [force-stop and relaunch]
Visible: Connect
Visible: Connected
      7 22222 AUTHENTICATED
      2 22222 CORE_COMMAND
```

Those two Core command starts are the first approved connection and the explicit reconnect. The authenticated-session count also includes auxiliary SSH connections; it is not the number of times the user tapped Connect.

## Manual pin and endpoint isolation

**Advanced: paste a host key** accepted the independently verified RSA pin on `22223`. Before rotation of the first endpoint, the manual endpoint's server counters were:

```text
Visible: tofu@127.0.0.1:22223
Visible: Connected
      6 22223 AUTHENTICATED
     18 22223 AUTH_REQUEST
      1 22223 CORE_COMMAND
```

## Rotation: rejection, cancellation, and explicit replacement

```text
Visible: SSH host key changed. Connection blocked. Verify the saved fingerprint through a trusted channel.
Visible: Host fingerprint: [original fingerprint]
Visible: SSH host key changed. Connection blocked. Verify the saved fingerprint through a trusted channel.
Visible: Host fingerprint: [replacement fingerprint]
Visible: Disconnected
… [Pi extension management opened]
Automatic updates off
```

The first warning followed Connect with the old saved pin. After **Cancel** in the replacement dialog, Kelpi still displayed the old fingerprint and a second Connect was blocked. The event filter on `22222` from rotation through both rejections, both probes, and approval of the replacement matched **0 authentication requests, 0 authenticated sessions, 0 Core commands**. Approval itself left the app disconnected. After an explicit Connect on `22222` and a separate Connect using the unchanged manual pin on `22223`, the same rotation window showed:

```text
Visible: Connected
Visible: Host fingerprint: [original manual fingerprint]
Visible: Connected
      2 22222 AUTHENTICATED
      1 22222 CORE_COMMAND
      2 22223 AUTHENTICATED
      1 22223 CORE_COMMAND
```

The app was uninstalled, the private reverses removed, and the disposable shell, server, fixture and emulator stopped. No physical device or user host was used.
