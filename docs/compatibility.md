# Kelpi compatibility

## Kelpi 0.5.0 prerelease candidate

### Changes since 0.4.1

- Connect multiple saved SSH hosts and search a combined Inbox across connected hosts ([#223](https://github.com/yDog-1/kelpi/pull/223), [#226](https://github.com/yDog-1/kelpi/pull/226)). Terminal shortcut keys are configurable ([#225](https://github.com/yDog-1/kelpi/pull/225)).
- Kelpi checks compatibility per operation for the selected Pi on the current host connection. Older compatible bridges can still serve chat; unsupported history does not disable chat or Core terminal access. An inconclusive check is not evidence that an operation is unsupported ([#232](https://github.com/yDog-1/kelpi/pull/232)).
- Release APKs pin the URL, SHA-256, and wire capabilities of the separate `kelpi-bridge-v0.5.0.ts` release asset. The bridge itself is not bundled, and debug APKs can inspect but cannot download it ([#233](https://github.com/yDog-1/kelpi/pull/233)).
- Bridge management is off until approved for an exact directory on a saved, pinned SSH host. First install requires separate confirmation. An authorized update does not restart the running Pi; start a new Pi or reload it to use the updated bridge. Disabling management leaves files in place, and cleanup review is read-only. Manual and Nix installations remain externally managed ([#234](https://github.com/yDog-1/kelpi/pull/234), [#236](https://github.com/yDog-1/kelpi/pull/236)).

### Compatibility and verification scope

See the [host setup guide](../host/README.md) for Linux/OpenSSH, Unix socket forwarding, and managed-directory requirements. The managed-host replay in [#236](https://github.com/yDog-1/kelpi/pull/236#issuecomment-8218477063) used an isolated Android 16 (API 36) emulator, Core 0.1.23, Pi 1.10.0, and pinned local bridge bytes. It does not establish public HTTPS delivery, signed in-place upgrades from 0.4.1, API 26 behavior, or physical-device compatibility. Physical-device verification is tracked in [#237](https://github.com/yDog-1/kelpi/issues/237).

## Kelpi 0.4.1

0.4.0 was tagged but its release build failed before signing and publication. 0.4.1 is the replacement candidate; the 0.4.0 tag is unchanged.

### Changes since 0.3.0

- On one connected SSH host, Inbox opens existing Pi sessions and shows activity reported by the verified Pi, including work started outside Kelpi. Inbox also supports per-agent pinning and unread state on that host. The pane map is read-only and opens existing local Core terminals.
- Live Pi chat can read retained messages on the current branch. **Open saved conversation** can read a retained conversation after Pi exits, without launching Pi or sending anything.
- Ordinary APKs include the production terminal renderer. The terminal's **Paste text** dialog accepts multiline text, and chat and terminal content stay above the on-screen keyboard. This is not direct Japanese IME input into the terminal.
- Kelpi keeps one SSH connection across ordinary backgrounding when Android and the network allow it, and can recover the original chat after a transport interruption without resending a prompt. Setup can suggest hosts from a user-selected SSH config; Kelpi does not apply the config as SSH policy.

Writing to shared Spaces, push delivery while SSH is disconnected, and direct Japanese IME input into the terminal are not included.

### Host compatibility

Use the [host setup guide](../host/README.md). For structured chat, enable SSH Unix socket forwarding and load the [Kelpi Pi extension](../host/pi/kelpi-bridge.ts) from the same revision as the app; restart Pi after updating it. Pi 1.10.0 is the tested host version. Use the matching extension for Pi-reported Inbox activity (including **Needs you** and **Done**) and live history. An older compatible bridge can still serve chat, but without activity evidence Inbox shows **Unknown** unless a response is streaming to Kelpi; without history support it cannot load live history. Core terminal access does not require the extension. The saved viewer instead needs Python 3 on the SSH host and a selected directory of retained Pi v3 `.jsonl` files; it does not infer the last active position.

### Verification scope

Earlier ordinary debug APKs were exercised on Android 16 (API 36) x86_64 emulators with disposable Linux/OpenSSH hosts, Core 0.1.23, Pi 1.10.0, and a synthetic model. See the individual records for [Inbox and Pi activity](evidence/170/status.md), [pinning and unread isolation](evidence/171/README.md), [history](evidence/pi-history/README.md), [pane map](evidence/174/ordinary-apk-api36.md), [terminal paste](evidence/terminal-paste.md), [keyboard](evidence/r01/keyboard-api36/README.md), [SSH continuity and recovery](evidence/b02/secure-lock-tcp.md), and [SSH config suggestions](evidence/ssh-config-suggestions/android-172.md). These results cover the APKs identified there, not a signed 0.4.1 APK.

Signed 0.4.1 installation, in-place upgrade from signed 0.3.0, and physical-device behavior are not verified. Track supplemental checks in [#202](https://github.com/yDog-1/kelpi/issues/202) and [#189](https://github.com/yDog-1/kelpi/issues/189). Earlier API 26 tests do not establish 0.4.1 compatibility on API 26.

## Kelpi 0.3.0

On one foreground SSH host, Kelpi can browse existing Herdr App Spaces and switch between live Pi chats while another agent is responding. Chat activity in the terminal list reflects prompts sent from Kelpi, not work started in another client. Space browsing is read-only. Kelpi cannot create Spaces or start agents in them. Push notifications are not available. The [notification fixture](evidence/n03/README.md) only posts synthetic events and is not part of the signed APK.

The [Space browsing](evidence/w01/README.md) and [parallel Pi chat](evidence/hc02/README.md) checks used separate debug APKs on an Android 16 (API 36) x86_64 emulator with Herdr App 0.1.21, Core 0.1.23, OpenSSH 10.6p2, and herdr-kt 0.3.0. The chat check used Pi 1.10.0, a synthetic model, and a renderer-enabled build. It verified overlapping responses, separate drafts, and terminal fallback. A separate [saved SSH host check](evidence/r01/saved-host-key-rotation.md) verified that Kelpi blocked a changed host key before authentication.

Use the [SSH host setup guide](../host/README.md). Structured chat requires SSH Unix socket forwarding and the matching Kelpi Pi extension. The signed v0.3.0 release includes the terminal renderer. Debug and PR preview builds at the v0.3.0 tag exclude it unless built with the renderer option. Current development builds require the renderer in ordinary debug APKs and in release APKs; this does not change the contents of older artifacts.

A separate [signed v0.3.0 APK check](evidence/r03/v0.3.0.md) verified installation and launch to SSH setup on a fresh API 36 x86_64 emulator. It did not test SSH or chat. These checks do not establish in-place upgrades, API 26, or physical-device behavior.

## Kelpi 0.2.0 (historical)

Kelpi uses `hc connect` over SSH to list and attach to existing Core terminals without the Python relay. Structured chat requires SSH Unix socket forwarding and the Kelpi Pi extension from this version. Without an eligible Pi socket, Core remains available. Terminal access requires a renderer-enabled build; standard debug and PR preview builds exclude the renderer. See the [host setup and migration guide](../host/README.md).

If you used a key restricted to the v0.1.0 relay's forced command, provision a separate dedicated SSH key with the permissions required by the new setup. Do not remove the restrictions from the old key to make it work with v0.2.0.

The [relay-free Core](evidence/r01/relay-free-core.md) and [Pi chat](evidence/r01/relay-free-pi.md) verification records cover the renderer-enabled debug APKs identified in those records. The tests used an Android 16 (API 36) x86_64 emulator, a disposable OpenSSH host, Core 0.1.23, and Pi 1.10.0. They do not establish signed APK behavior, in-place upgrades, API 26 behavior, or physical-device compatibility for v0.2.0.

## Kelpi 0.1.0 (historical)

These historical notes cover the one-host prototype and its relay-based debug build, not the current relay-free builds. The Android results apply to an ordinary debug APK built with the [optional terminal renderer](evidence/s04-view/README.md#opt-in-to-production-packaging) enabled using `-PkelpiProductionTerminal=true`. The tested APK has SHA-256 `47143dfe9f401ac87a16e4ff090360e2d60fd59290bbbee364e5c6825b35e9a6`. These results do not verify a signed release.

### Foreground walkthrough

The same debug APK, built from `aa0fe2b`, passed the foreground walkthrough on Android 8.0 (API 26) and Android 16 (API 36) x86_64 emulators with a second Core client attached. The walkthrough covered SSH with an imported key, wrong host-key rejection, streaming, terminal fallback, a confirmation dialog in the terminal, lost-acknowledgement recovery, separate drafts, and explicit disconnect without ending the original session.

The Android walkthrough used a disposable Linux x86_64 host with herdr-core 0.1.23, Pi 1.10.0, OpenSSH, and a synthetic model. The API 26 run did not retain exact host OS, OpenSSH, or Python versions. The separate [host relay check](evidence/r01/README.md) passed on x86_64 NixOS with the same Core and Pi versions, OpenSSH 10.6p2, and Python 3.14.10. That check did not exercise Android or a real model provider.

Follow the [host setup guide at v0.1.0](https://github.com/yDog-1/kelpi/blob/v0.1.0/host/README.md#set-up-a-host) to prepare a dedicated account, install the SSH relay, and authorize a public key. Verify the SSH host public key through a trusted channel before connecting. Start Pi with the Kelpi bridge already loaded to use structured chat. Other live Core terminals remain available without a chat composer. Use the terminal for standard dialogs and custom extension interfaces.

If Kelpi cannot confirm a sent prompt, it reports an unknown outcome. Use **Reconnect** to check the original run without sending the prompt again.

### Credential storage and backup

A separate API 36 x86_64 run with the same debug APK verified that an app-generated RSA key authenticated to an SSH fixture. Kelpi reused the key after a force-stop and reopen of the saved host. That run did not use Core or establish whether plaintext keys appeared in storage or logs.

On the stock Android 16 x86_64 emulator (SDK image `system-images;android-36;default;x86_64`, revision 2), the same debug APK saved an imported test credential and reopened the same profile after two force-stops. Scoped app storage and a complete log observation found no test key markers. The LocalTransport fixture restored only its expected test file. Android refused backup of the ordinary app. An explicit restore from the same set restored zero packages, and the profile was absent before and after restore. See the [K02 storage procedure](evidence/k02/backup/README.md#focused-r01k02-ordinary-apk-storage-verification).

On stock Android 8.0 (API 26, x86_64 SDK image revision 1), the same debug APK saved an imported test key and reopened the same profile after two force-stops. Scoped app storage checks found no test key markers. The LocalTransport fixture restored only its expected test file. Android refused backup of the ordinary app. After a clean reinstall, explicit restore from the same set restored zero packages. The profile was absent before and after restore. Android suppressed log lines in earlier observations, so the absence of private keys in API 26 logs remains unverified.

### Limits

For this prototype, use a dedicated SSH key that is not authorized on production hosts. To revoke the key, remove its public key from the test host's authorized keys. Do not use production secrets for testing.

The emulator results do not establish cloud backup, physical-device behavior, or manufacturer-specific device transfer. An unsigned release APK was inspected for renderer packaging and backup configuration, but inspection does not establish runtime behavior. See the [R03 signed APK distribution record](evidence/r03/README.md) for separate verification of the published v0.1.0 APK.

The walkthrough does not establish screen-off connectivity, automatic recovery after a full network outage, missed notification delivery, conversation history or resume, simultaneous hosts, or switching among multiple live structured chats. Starting agents in shared spaces is part of the [parallel implementation milestone](roadmap.md#4-parallel-implementation-in-herdr-app-spaces). General terminal lifecycle controls remain [later work](roadmap.md#5-later-features). Password authentication is not supported.
