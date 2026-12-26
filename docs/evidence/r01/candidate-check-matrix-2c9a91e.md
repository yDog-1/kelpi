# R01 evidence applicability for `2c9a91e`

This matrix records evidence for one historical candidate, not the current state of `main` or approval to release. The tested ordinary debug APK is from commit `2c9a91ea66495d5f3d13e329e21f07b28b1b1061`, SHA-256 `d3a96599644d5e58696c1c2b608e27f98cc4ddb953181ed2f94dc6f3adfa715c`. The [candidate rotation record](saved-host-key-rotation-2c9a91e.md) identifies its renderer, build command, inspection, and API 36 environment. The digest identifies bytes, not independent build provenance. The criteria for reuse are in [R01](../../roadmap.md#r01-public-release-checks).

| R01 check | Evidence and applicability | Remaining boundary |
| --- | --- | --- |
| Cold reopen | [#154's candidate check](saved-host-key-rotation-2c9a91e.md) force-stopped the app, reopened the saved host over direct SSH, and listed the original shell. | API 36 emulator, ordinary debug APK, one host. It did not open the renderer or exercise Pi. |
| Two clients, terminal fallback, disconnect | [#151](candidate-foreground-d49ff58.md) observed all three over direct SSH on API 36, but its APK was built at `d49ff58`, SHA-256 `ae915a12a885ba0faf4026f47624746ee41f9f6843eb48fd218bb17345091618`. Its separate cold-reopen run used a forced-command wrapper. | Relevant prior smoke, not a candidate APK run. The launcher and setup changed after that build. For candidate-specific coverage, repeat the three direct-SSH observations using the route in #151 and the candidate APK. |
| Changed host key | [#154](saved-host-key-rotation-2c9a91e.md) used the candidate APK. The app blocked the changed key; a bounded server journal window recorded one connection and no accepted authentication or session start. Restoring the original key allowed reconnect. | API 36 emulator and the recorded OpenSSH configuration only. |
| Imported key, files, logs, backup | [The candidate's API 36 offline run](storage-api36-2c9a91e.md) confirmed LocalTransport backup exclusion with a positive restore control. After import and force-stop, the saved profile appeared, and candidate file snapshots had no matching key markers. The earlier [API 36 storage run](storage-api36.md) also observed imported-key reauthentication and scoped logs on `5cb4094`. | No continuous candidate log window was established. Neither an offline reopen nor #154's generated-key check proves imported-key reauthentication on the candidate. See the bounded rerun below. |
| Lost acknowledgment | [#156's candidate check](lost-pi-ack-2c9a91e.md) observed one accepted prompt, an unknown outcome after the drop, and recovery on the original Pi after one explicit reconnect. | Counts do not establish absence of repeat wire submissions. [#159](lost-pi-ack-1e05ca9.md) separately recorded one `prompt-v4` and one `status` at the bridge dispatch point on `1e05ca9`, after #153. It did not capture all wire submissions. |
| Drafts | [API 36 drafts](drafts-api36.md) restored two exact unsent drafts to their respective Pi sessions on one saved host after force-stop, without submitting either. The tested APK came from #144, associated with `815f23c`, SHA-256 `abc30db4681570b3489d2defa653d76c38b30155b37dbbc820bce040db2903e0`. | Relevant to the same one-host session path, not a candidate APK run. It does not establish cross-profile UI isolation, host replacement, reboot, or release behavior. Repeat the linked two-session recipe on the candidate for direct evidence. The one-host UI removes local drafts with **Remove host**, so that action is not a cross-profile isolation test. |

## Trace the differences

From this repository, these commands list the changed paths and show the production changes that affect the applicability judgment:

```sh
git diff --name-status d49ff58 2c9a91e -- app
git diff d49ff58 2c9a91e -- app/src/main/kotlin/jp/ydog/kelpi/MainActivity.kt app/src/main/kotlin/jp/ydog/kelpi/setup/SetupScreen.kt
git diff --name-status 5cb4094 2c9a91e -- app
git diff 5cb4094 2c9a91e -- app/build.gradle.kts app/gradle.lockfile
git diff --name-status 815f23c 2c9a91e -- app
git diff 815f23c 2c9a91e -- app/src/main/kotlin/jp/ydog/kelpi/chat/ChatController.kt
```

The earlier storage build and candidate have no source diff in the manifest or credential-store paths. The candidate changes the launcher and setup UI, and changes build configuration and the dependency lock. The earlier storage run already used a production renderer, but its APK is different. Unchanged source files do not establish binary or runtime equivalence.

The draft-store, `ChatRoute.kt`, and `ChatScreen.kt` paths did not change between `815f23c` and the candidate. `ChatController.kt` changed the phase shown while received text is empty, and launcher and setup UI changed. These facts support the narrow historical comparison; they do not prove a candidate replay occurred. [#153](https://github.com/yDog-1/kelpi/pull/153) changed reconnect handling and [#157](https://github.com/yDog-1/kelpi/pull/157) changed the Space list after this candidate. The newer lost-ack run includes #153 but not #157. Reassess affected paths for a later candidate.

## Bounded candidate storage check

For a candidate-specific log result, use the exact APK and follow the [K02 procedure](../k02/backup/README.md#check) on a fresh, isolated API 36 emulator without SSH or external networking. Verify its digest and run the [ordinary APK inspector](saved-host-key-rotation-2c9a91e.md#commands-and-scratch-adaptation). Start the scoped collector before generating the synthetic key. Require continuity and both boundaries through the last observation. Keep the log, file snapshot, and backup results separate. The earlier offline result does not pass the log check.

For imported-key authentication, use a separate isolated direct-SSH lease and follow [the authenticated API 36 route](storage-api36.md#import-and-restart). Require a fresh server-side acceptance of the imported key after force-stop and **Connect**. Do not combine SSH with the offline K02 lease. These are proposed checks, not results from this matrix.

## Limits

[API 26 storage](storage-api26.md) found backup and file observations on an older APK, but its log result is unknown. The [live log control](storage-api26-log-control.md) found suppression without installing Kelpi. Neither proves API 26 log coverage for the candidate. No cited run establishes physical-device logging, cloud backup, device migration, or all possible key representations. Test those separately before making those claims.

No cited result establishes full R01, release-build behavior, signed APK installation, or publication. The [release guide](../../releasing.md) requires separate release and distribution checks. This matrix records no new device or host test.
