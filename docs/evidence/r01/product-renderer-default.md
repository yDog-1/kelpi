# #140: ordinary debug APK renders the live Pi reply on API 36

**Passed.** The ordinary launcher opened chat, the terminal rendered the exact reply to a fresh structured prompt, and **Back to chat** returned to the same live Pi without another send.

## Artifact and launch

Used the supplied default build output `app/build/outputs/apk/debug/app-debug.apk` from the #140 worktree (base `e804ba1`, with local changes). No APK rebuild or archived APK. The source file before and after the run, the lease copy before install and Android's installed `base.apk` all had SHA-256:

```text
8a3b9c3f233c54575b0cbc86378dcfcb47479fd4474a3f6ca158d0bcb98325cf
```

This matches the [earlier opt-in APK](foreground-5cb4094.md) byte for byte. The build checks below establish that the default Gradle invocation produced the artifact; the emulator run checks its behavior.

Android 16 x86_64, API 36 build `BE2A.250530.026.D1`, resolved MAIN/LAUNCHER to `jp.ydog.kelpi/.MainActivity`. Starting that component with MAIN/LAUNCHER reported **Status: ok**, **LaunchState: COLD**. Two earlier leases stopped before setup: package-only `am start` could not resolve the implicit intent, even though the package manager found the launcher in the second lease. Neither attempt reached chat. Both cleaned up.

## Observations

1. Verified the host fingerprint against the disposable guest's serial-console key. Authorized Kelpi's generated public key, connected and selected **W01-Alpha → t2**. Sent `w01control1798175949` once. Chat showed **Response finished**, `W01 reply w01control1798175949` and **Response completeness is unknown.**
2. Tapped **Open terminal**. The screenshot showed the answer independently of the guest transcript. Below **t2**, the terminal showed Pi v1.10.0, the bridge extension, the structured prompt, and this reply:

   ```text
   W01 reply w01control1798175949
   ```

3. Tapped **Back to chat** without reselecting. The screen still showed **Connected**, **W01-Alpha**, **t2 (selected)**, the same finished answer and the **Message** field. **Disconnect** returned to **Connect**.
4. At selection, in the terminal, after returning and after disconnect, Kelpi PID/start ticks stayed `2233/3529`. Core reported live `t2`, PID and foreground PID 902, start ticks 912. Pi's session header SHA-256 stayed `1b05810cc610f321cb72e5cb93f0ed06d2af53b8b5af625e538763a21b0548fd`. At each post-send sample, independent `hc read t2 --lines 100` output contained the prompt and answer. The model recorded one request. The byte-identical post-send transcripts contained one matching custom prompt and one assistant answer.

![Cropped Android terminal screenshot showing the exact synthetic reply](product-renderer-default.png)

## Packaging checks

- Ordinary `:app:assembleDebug` and `:app:assembleRelease` failed without the release renderer publication and refused an invalid publication. In the JVM-only and fixture modes, the ordinary debug and release APK tasks were unavailable. The lean JVM tests, fixture build and three development variant builds passed.
- With the exact release renderer publication in place, both ordinary APKs passed the [product check](APK-CHECK.md#check-the-product-renderer). The unsigned release APK had SHA-256 `7d650a3fbeeb0135d2b138bfd94031af0e190a7ec327839d84f71a018386081a`. `lintRelease` passed and `apksigner verify` reported no signature. No APK was signed for release or published.
- The product and lean JVM modes each passed 211 unit tests. The APK checker rejected a renderer-free artifact and the [renderer control suite](APK-CHECK.md#inspection-limits-and-regression-controls) passed.

## Rerun this check

1. Use the [W01 pinned inputs and private lease](../w01/stale-send/README.md) on unprivileged Linux with the [API 36 keyboard probe](keyboard-api36/README.md) setup. Use a scratch copy of the driver, not the full keyboard sequence. Supply the absolute path of the new default APK, set `W01_APK_SHA256` to its independently checked digest and retain the copy check. Use only the lease's private ADB device array. The run verified private user, network, PID and mount namespaces, private procfs and /tmp, loopback only, no external routes and only emulator-5690. Reverse 22222 to the disposable NixOS guest (Core 0.1.23, Herdr App 0.1.21, offline Pi 1.10.0, checkout bridge and W01 loopback model).
2. Replace W01's explicit start line inside the lease with the following. Compare the installed hash to the input before proceeding.

   ```bash
   intent=(-a android.intent.action.MAIN -c android.intent.category.LAUNCHER)
   launcher=$("${device[@]}" shell cmd package resolve-activity --brief --user 0 "${intent[@]}" jp.ydog.kelpi | tr -d '\r' | tail -1)
   [[ $launcher == jp.ydog.kelpi/.MainActivity ]]
   "${device[@]}" shell am start -W --user 0 "${intent[@]}" -n "$launcher"
   installed=$("${device[@]}" shell pm path jp.ydog.kelpi | tr -d '\r')
   "${device[@]}" exec-out cat "${installed#package:}" | sha256sum
   ```

3. Keep W01's `ui.py start` at density 280. Use [driver.sh](keyboard-api36/driver.sh) for direct key authorization, connect and one fresh `w01control$(date +%s)` positive turn. Sample identity before sending. Tap **Open terminal**, wait four seconds, then use `"${device[@]}" exec-out screencap -p > terminal.png` inside the lease. Inspect the actual pane for the full new reply. Tap **Back to chat** and verify the selection, reply and composer before disconnecting.
4. Repeat the identity and transcript checks above using `pidof`, field 22 of each process's `/proc/PID/stat` (use Android `run-as jp.ydog.kelpi` for Kelpi), `hc get t2 --json` and the keyboard driver's guest captures. Compare the session header including its newline. Do not send keyboard turns.
5. Uninstall Kelpi, run `stale-send stop` and let the lease remove the reverse mapping and stop the emulator, VM and ADB server. This run reported **STOPPED**, no remaining namespace processes or TCP listeners, scratch removed and exit 0.
