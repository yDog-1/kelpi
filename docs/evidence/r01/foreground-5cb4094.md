# R01: one foreground host on API 36 at `5cb4094`

One isolated emulator run passed the foreground checks below. The reconnect check covered a completed prompt, not an interrupted send. This is not full R01 acceptance.

## Artifact and environment

Built `5cb409498b30ef511a7f9c7e784caa4b6e3acf43` with `./gradlew --offline -PkelpiProductionTerminal=true :app:assembleDebug` and the SDK 36.0.0 AAPT2 override. The ordinary `jp.ydog.kelpi` debug APK (0.3.0, code 3, herdr-kt 0.3.0) had SHA-256 `8a3b9c3f233c54575b0cbc86378dcfcb47479fd4474a3f6ca158d0bcb98325cf`. The lease checked the copied APK against that digest before installation. Android cold-started `jp.ydog.kelpi/.MainActivity`.

Gradle verified an existing [production renderer publication](../s04-view/README.md#opt-in-to-production-packaging) against the [pins](../../../gradle/terminal-renderer.properties) and notice hashes. The receipt identified ConnectBot `e3f4bdc3b3b5563fee54b0eca4b50d0e611bfd07`, patched tree `9cf4d2ec32657516dcf74d0ca00b71f3fb17a59f`, variant `release`, AAR SHA-256 `77862d8928fb617fc8e13f991f59b3a062a4293e36fb16ee1698d73d75832d83`. The [ordinary APK inspector](APK-CHECK.md) passed with the pinned notice hashes. Each of the four packaged renderer native libraries matched the receipt's AAR byte for byte. This run exercised only `x86_64`. An initial configuration attempt with only the development publication failed before producing an APK.

Used the [W01 isolation and live Pi setup](../w01/stale-send/README.md) with these changes:

- Used the APK above on Android 16 x86_64, build `BE2A.250530.026.D1`, emulator 37.3.9. Verified private user, network, PID and mount namespaces, private procfs and `/tmp`, loopback only, no external routes, and a private ADB server with only the named emulator. Reversed port 22222 to the disposable NixOS guest.
- Used OpenSSH 10.6p2, Core 0.1.23, Herdr App 0.1.21 and Pi 1.10.0 with the checkout's bridge and W01 loopback model. Allowed the guest test account to read the SSH journal. Authorized Kelpi's generated RSA public key without W01's forced command or delay. Provisioning and the second client used a separate disposable Ed25519 key.
- Drove the ordinary UI with the W01 selectors and inspected the rendered screens. Used **All terminals** after restart. Kept an interactive `hc attach t2` open through the chat, terminal switches, disconnect and reconnect.

## Observations

| Check | Result |
| --- | --- |
| Wrong host key before authentication | **Passed.** Verified a deliberately different RSA fingerprint in setup, generated and authorized the client key, then tapped **Save & Connect**. Kelpi reported **SSH host key changed. Connection blocked.** The guest SSH log recorded `JSchChangedHostKeyException` from the client and a disconnect marked `[preauth]` on the same connection. No authentication succeeded and no SSH session opened. The wrong fingerprint remained visible after force-stop and relaunch. |
| Generated key reuse | **Passed.** Removed the wrong profile. Verified the real host fingerprint against the guest serial console, generated a new key, authorized it and connected. After another force-stop and cold launch, **Connect** restored the list without key entry. OpenSSH accepted the same generated RSA fingerprint before and after restart. |
| Two clients and Pi terminal | **Passed.** Sent one distinct chat prompt to `t2`. Android showed **Response finished** and the prompt-specific answer, also visible in the attached client and in Kelpi's **Open terminal** view of `t2`. Android also said **Response completeness is unknown.** The check compared the answer text, not a completeness guarantee. |
| Terminal fallback | **Passed.** A separate `sh` terminal (`t3`) showed the Pi extension warning and **Open terminal**, with no **Message** or **Send**. The renderer showed the command, fresh marker output and shell prompt after `hc send` from the guest. |
| Saved-host reconnect without replay | **Passed for a completed turn.** Used **Disconnect**, **Connect**, then reselected `t2` and saw **Ready to send**. Before disconnect, six seconds after reselection and again before the next disconnect, the model had one request and Pi had one matching structured prompt entry. |
| Explicit disconnect | **Passed.** On both disconnects, the operator observed the ADB-forwarded SSH connection disappear from the established TCP socket list while the second client's SSH socket remained. After the final disconnect, that same `hc attach` process (PID 1255) submitted a different prompt and displayed its answer. Core still reported `t2` live, Pi PID 851, start ticks 918. The Pi session header digest was unchanged. |

The final model count was two. The Pi session file contained one session header, one Kelpi custom prompt, one ordinary user message matching the second prompt, and its matching assistant answer. The second prompt was terminal input, not a second structured send.

## Setup, cleanup and limits

An earlier lease with this APK stopped after key generation because **Save & Connect** was off screen. It made no app connection. The fresh lease used W01's scroll to the enabled button and covered all rows above. The second client detached after the checks. The test stopped the fallback shell, uninstalled Kelpi, stopped the fixture and removed the reverse mapping. Both leases reported no remaining namespace processes or TCP listeners and removed their scratch directories. The completed run exited 0.

This run did not exercise a lost acknowledgement, interrupted stream, automatic network recovery, Android terminal keyboard input, imported credentials, other Android versions, physical devices, or storage and backup controls. Saved-key reuse establishes authentication after restart only. A [separate keyboard run](keyboard-api36/README.md) used the same APK for LatinIME taps and injected key events.
