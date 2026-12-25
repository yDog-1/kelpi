# Recover unsent drafts after an Android force-stop

**Partial R01/D01 evidence, API 36 only.** The saved SSH profile is not the [D01 notification disclosure setting](../d01/README.md). The ordinary launcher offers Android notification permission and system settings, not a disclosure choice. At `815f23c`, `setNotificationDisclosure` has no caller in `main` or `connectedTerminal`. Disclosure recovery remains unverified (N03). No preference or app file was injected.

See the [sanitized lease observations](drafts-api36.txt). The one-host UI offers **Remove host**, which explicitly removes local credentials and drafts. This check keeps the original host. It does not establish isolation between profiles sharing a Pi ID, host replacement, key rotation, reboot recovery, or chat retention.

## Artifact and environment

- Evidence checkout: `815f23cd68bc1476f91d19d40466c600a9fe85e6`. Used the supplied ordinary debug APK from PR #144, run `51731998155`, artifact `17826699372`. No rebuild. Verified SHA-256 before install: `abc30db4681570b3489d2defa653d76c38b30155b37dbbc820bce040db2903e0`. The digest identifies the supplied bytes, not a build of the merge commit.
- Android 16, API 36 x86_64, build `BE2A.250530.026.D1`, emulator 37.3.9. Private ADB server and fresh AVD in a loopback-only namespace without external routes. No physical device.
- Disposable NixOS OpenSSH guest, Core 0.1.23, Herdr App 0.1.21, Pi 1.10.0, repository bridge, and loopback model. ADB reverse forwarded port 22222 to the guest. Kelpi generated the client key. The UI probe checked the host fingerprint against the guest console key.

## Observations

**Pass for two unsent drafts on one saved host.** Both launches of `jp.ydog.kelpi/.MainActivity` reported **COLD**. Android PID 1834 disappeared after force-stop. PID 3658 opened **Saved host** as **Disconnected** with the same username, loopback address, port, and verified fingerprint. **Connect** worked without re-entering credentials. The test explicitly reselected sessions, not the previous screen.

| Live Pi | Before force-stop | After reconnect |
| --- | --- | --- |
| Alpha, `t2`, PID 906, start ticks 1472 | Empty, then marker A and **Draft saved**. A returned after visiting Beta. | Exact A only |
| Beta, `t4`, PID 949, start ticks 1562 | Empty after editing Alpha, then marker B and **Draft saved** | Exact B only, both before and after revisiting Alpha |

The UI check compared the entire editable value, not a substring. **Draft saved** also appeared on empty fields, so the label alone was not evidence of a write.

Before connecting, before force-stop, while stopped, and six seconds after the final selection, both bridge session IDs were distinct and unchanged. Core addresses, PIDs, and process start ticks matched throughout. Both Pi files retained their original SHA-256 and only three rows: `session`, `model_change`, and `thinking_level_change`. The model request log stayed empty. Neither Pi recorded a prompt from either draft.

Two earlier attempts stopped at the initial host check, before editing drafts. The first omitted the bridge protocol version. The second incorrectly expected a header-only Pi file. These were probe errors, not product failures. Each attempt used a fresh lease. The successful run uninstalled Kelpi and stopped the fixture. All three runs removed their private scratch and left no namespace processes or TCP listeners.

## Repeat the check

Use the [isolation guide](../test-isolation.md) and the [W01 replay inputs](../w01/stale-send/README.md#replay). Use a fresh lease for every attempt. Do not run the stale-send scenario: it submits prompts and changes the desktop layout.

1. In a scratch copy of the W01 harness (preserve its relative paths), change the loop in `fixture.py` from `('Alpha',)` to `('Alpha', 'Beta')`. Keep the separate Pi session files and loopback model. In `replay.sh`, use `handler=reconnect` instead of `handler=android` for direct Core access. Keep the default scenario, without the TCP relay.
2. Set `ANDROID_HOME` to the SDK root containing the W01 image. Set `W01_APK_SHA256` to the expected digest. Pass the ordinary APK as the sole argument. Keep the launcher's isolation, clean-install checks, and cleanup trap. Use MAIN/LAUNCHER for `jp.ydog.kelpi/.MainActivity`. Keep `ui.py start` and the authorization of the generated public key. Replace everything from `python3 ui.py connect` onward with the steps below, inside the lease. Use the existing `device` array for ADB and `ssh_guest` for independent host checks.
3. Take a host sample as described below. Select **Save & Connect**. Compare the saved username, host, port, and fingerprint with the provisioned guest. Under **All terminals**, select Alpha's Core address. Require **Ready to send** and an empty **Message** field. Type a unique synthetic marker. Dismiss the keyboard and wait for the exact field value and **Draft saved** together. Repeat with Beta and a different marker. Never press **Send**.
4. Return to Alpha. Require only its exact marker. Sample the host again. Record `pidof jp.ydog.kelpi` on Android, run `am force-stop jp.ydog.kelpi`, and require no PID. Sample the host while the app is stopped.
5. Relaunch the same activity. Require a different PID and the same endpoint and fingerprint under **Saved host**. Select **Connect** without entering credentials. Select Beta, Alpha, then Beta. At each selection check the saved host, **Connected**, the selected address, **Ready to send**, and the exact editable text together. Reject any appearance of the other marker. After six seconds, sample the host again and recheck the Android PID.
6. Uninstall only the test package and run `ssh_guest 'stale-send stop'`. Require the launcher's namespace and scratch cleanup checks even on failure. Keep logs private. Discard credentials and raw captures.

### Host sample

For each entry in `~/.w01-stale-send/state.json` in the guest, check `hc get ADDRESS --json` for a live terminal with the recorded PID. Compare field 22 of `/proc/PID/stat` with the recorded start ticks. Send one newline-terminated `{"op":"identity","version":4}` over the guest's Unix socket `~/.kelpi-pi/PID.sock`. Compare the reply's `identity.pid`, `startTicks`, and `sessionId` with the process and the session file header. Require distinct session IDs and unchanged tuples across samples.

Record the SHA-256 and row types of both session files at each sample. Require unchanged digests, no prompt or message rows, and an existing, zero-byte `~/.w01-stale-send/requests.jsonl`. A missing file or changed identity invalidates the comparison. A confirmed delivery or an incorrect restored field on the verified target fails the check.
