# R01 candidate foreground smoke at `d49ff58`

Two fresh API 36 leases exercised the [R01 foreground smoke observations](../../roadmap.md#r01-public-release-checks) on the same APK. The first reopened a saved host after a cold start with W01's forced-command wrapper. The second used direct SSH and checked a second Core client, terminal fallback, and explicit disconnect. No single direct-SSH run covered the full sequence.

## Artifact and environment

The ordinary debug APK was built from clean commit `d49ff5852bd1c97f9e5d62912c5ac28bbf851eab` with `nix develop --offline --command ./gradlew --offline --no-daemon :app:assembleDebug`, using a private copy of the Gradle caches. No fixture or development variant flags were set. Its SHA-256 was `ae915a12a885ba0faf4026f47624746ee41f9f6843eb48fd218bb17345091618`. The [ordinary APK inspector](APK-CHECK.md) passed. The copied production renderer receipt identified ConnectBot `e3f4bdc3b3b5563fee54b0eca4b50d0e611bfd07`, patched tree `9cf4d2ec32657516dcf74d0ca00b71f3fb17a59f`, release variant and AAR SHA-256 `77862d8928fb617fc8e13f991f59b3a062a4293e36fb16ee1698d73d75832d83`. The digest identifies the APK bytes; it is not independent build provenance.

The first lease used the [W01 live Pi setup](../w01/stale-send/README.md) and its pinned local tools: API 36 x86_64 image `BE2A.250530.026.D1`, emulator 37.3.9, Core 0.1.23, Herdr App 0.1.21, Pi 1.10.0 and a loopback synthetic model. The replay verified private user, network, PID and mount namespaces, private procfs and `/tmp`, loopback-only networking, the private ADB server, and the named emulator. It installed the APK after matching its digest and cold-launched `jp.ydog.kelpi/.MainActivity`. The guest used W01's synthetic credentials and forced-command wrapper; this run does not independently verify an unrestricted host setup.

For this narrower check, a temporary copy of W01's replay and UI driver replaced the stale-send steps with a force-stop, ordinary launcher start, saved-host **Connect**, reselection of the same Space and Pi terminal, and one prompt. The W01 setup and cleanup guards were retained. The temporary driver was not retained as a reusable test.

## Observations

- Setup displayed the guest host fingerprint and generated a disposable Kelpi key. The app connected and selected the guest's live Pi terminal in `W01-Alpha`.
- After `am force-stop` and a new `MainActivity` launch, **Connect** reopened the saved host without re-entering a key. The same terminal became ready for chat. This does not establish private-key storage or backup exclusion.
- A single synthetic prompt produced **Response finished** and its prompt-specific reply in Kelpi. The model recorded one matching request and Pi's session recorded one matching structured prompt. The W01 fixture verified the original Pi PID and start time while counting. No independent Core viewer was attached, so this does not pass R01's two-client observation.

## Cleanup and limits

The replay uninstalled the app and stopped the fixture. It removed the reverse mapping, stopped the emulator, guest and private ADB server, and reported no remaining processes or TCP listeners in the private namespace. Its owned scratch was removed. The replay exited `0`.

## Fresh-lease foreground follow-up

A second fresh W01 lease installed the same APK after checking its digest. It used the same pinned API 36 image, emulator, Core, Herdr App, Pi, and synthetic model. The private namespace, loopback-only, ADB ownership, emulator identity, and cleanup checks passed again. The guest set `HC_SOCKET` to an explicitly owned private Core socket and verified its owner and peer process. Kelpi's generated key was authorized without a forced command. A separate disposable SSH key ran the second client.

| Check | Observation |
| --- | --- |
| Two clients | An independent `hc attach` stayed open on `t2`. Kelpi showed **Response finished** and the matching synthetic reply. The attached client also received that reply while Kelpi remained connected. The model and Pi session each recorded the Kelpi prompt once. |
| Terminal fallback | In the same Space, `t1` was a live shell without a Pi extension. Kelpi displayed the extension-unavailable warning and **Open terminal**, without **Message** or **Send**. The terminal opened as `t1`. A screenshot showed the renderer and `sh-5.3$` prompt. The earlier shell startup marker was not visible in that screenshot. |
| Explicit disconnect | The private ADB server's established socket to the guest SSH forward disappeared after **Disconnect**. The same attached client process remained alive, submitted another synthetic prompt, and received its reply. Core still reported the original Pi at PID 903 and start ticks 1590. |

The second lease uninstalled Kelpi and stopped the fixture, emulator, guest, and private ADB server. It removed the reverse mapping and reported no remaining namespace processes or TCP listeners. Its scratch was removed and the replay exited `0`. The screenshot and temporary driver were not retained.

The direct-SSH follow-up did not repeat the cold-start check. Neither lease tested wrong-host-key rejection, storage and backup exclusion, interrupted-send recovery, drafts, release-build behavior, physical hardware, or signed distribution. This record does not establish full R01 acceptance.
