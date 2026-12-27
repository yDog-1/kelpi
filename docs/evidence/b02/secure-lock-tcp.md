# Secure lock and SSH recovery on the ordinary APK

This record covers [#114](https://github.com/yDog-1/kelpi/issues/114). It does not close the issue or establish physical-device behavior.

## Artifact and isolation

- Ordinary renderer-enabled debug APK built from clean `a102b38bf3dba774df8dd82e691fb796e8e52207`. SHA-256: `d8f3863f246743e5b276a6b4fc6078fb2055a0e9d39eb09110383bfd111001e8`.
- Android 16, API 36, build `BE2A.250530.026.D1`, x86-64. Emulator `37.3.9.0`, herdr-kt `0.4.0`, Core `0.1.23`, and Pi `1.10.0`.
- Fresh emulator, private ADB, and disposable OpenSSH guest in a loopback-only namespace. Pi ran interactively in Core with a synthetic model. Kelpi used the guest's independently verified host key. Only the Android transport passed through the cut proxy over ADB reverse. Provisioning and the local Pi observer bypassed it.

## Turn completed during the locked outage

The replay sent one marked prompt in the connected chat. Kelpi showed **Receiving…** after the first model fragment. Android then reported `deviceLocked=1`. The proxy closed two Android SSH streams and withheld forwarding new connections. A separate guest observer confirmed that the Pi journal contained the exact completed reply before the proxy reopened.

The guest recorded a new authenticated `hc connect` while Android still reported `deviceLocked=1` and Kelpi was hidden. After unlock, the original chat showed **Response interrupted**. One tap on the chat's **Reconnect** control recovered the exact answer and **Response finished**, without tapping **Send** again. The transport reconnected automatically. Restoring this in-flight reply required a separate status check.

The guest verified that the Core terminal, Pi PID and start ticks, and journal session ID were unchanged. The Pi journal recorded one marked `kelpi-s02-prompt` receipt. The loopback model recorded one call with that marker. The single receiving bridge used an instrumented scratch copy. From before Send through recovery and disconnect, its audit recorded one `prompt-v4` dispatch and one `status` dispatch. The audit covers bridge dispatch, not requests rejected before dispatch or every packet on the wire.

The app showed **Disconnected** after the in-app action. The proxy had no open streams and logged no new connection in the following 120 seconds. Kelpi logged no new SSH attempt, and its connection foreground service was absent at the final sample. The original Pi remained live. The product and both cleanup checks passed.

## Control: turn settled before the cut

| Action | Android | SSH | Host-side Pi |
| --- | --- | --- | --- |
| Switch to Settings and back | Settings was the resumed app while Kelpi was hidden. Kelpi returned to the selected chat. | The authenticated Core connection tuple stayed the same. | The held turn remained in the original Pi. |
| Lock and unlock without interruption | A disposable PIN protected keyguard. Android reported keyguard shown, then dismissed after unlock. | The authenticated Core connection tuple stayed the same. | The same Pi terminal was selected. |
| Cut TCP while locked | The app stayed hidden behind secure keyguard. After unlock, it displayed the exact reply and **Response finished** without **Send** or **Reconnect**. | The proxy closed the original stream. The guest recorded a different authenticated Core tuple before unlock. | The turn had settled before this cut. Core terminal, PID, and process start ticks matched. The Pi journal and loopback model each recorded the single marked prompt once. |
| Tap **Disconnect** | The app showed **Disconnected**. | All proxied streams closed. No new proxy connection opened during a 120-second watch. | The same Pi remained live with the same reply and prompt counts. |

Both cleanup checks passed. This control did not audit bridge dispatches. Two earlier attempts stopped before confirming a cut: the first could not observe the keyguard state, and the second used a single-stream proxy assertion during a two-stream turn. Neither is a product result.

## Limits

A TCP cut is not Android route loss, physical radio loss, or Doze. The cut took place with the secure keyguard awake. The lock result applies to the disposable API 36 emulator and does not establish behavior during prolonged screen-off idle. The cause of the original v0.3.0 disconnect remains unknown. Keep hardware verification in [#114](https://github.com/yDog-1/kelpi/issues/114) and record it separately with the [physical worksheet](physical-results.md).

Reuse the prior [reachable-host emulator reboot](https://github.com/yDog-1/kelpi/pull/127) and [completed-reply regression](https://github.com/yDog-1/kelpi/pull/130) as separate evidence. The reboot used a Core shell and manually restored emulator Wi-Fi. Neither result is a reboot of the APK in this record.
