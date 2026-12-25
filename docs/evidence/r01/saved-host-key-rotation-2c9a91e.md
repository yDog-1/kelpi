# Saved-host key rotation at 2c9a91e

## Result

The focused saved-host rotation check passed on 2026-12-25 UTC on a disposable API 36 emulator and Core guest. It does not complete R01 or establish release-build, physical-device, Pi, or terminal-rendering behavior. The test observed the shell in the session list; it did not open the terminal renderer.

## Artifact and environment

- Candidate commit: `2c9a91ea66495d5f3d13e329e21f07b28b1b1061`.
- Ordinary `:app:assembleDebug` APK, `jp.ydog.kelpi` version `0.3.0` (code 3), target API 36: SHA-256 `d3a96599644d5e58696c1c2b608e27f98cc4ddb953181ed2f94dc6f3adfa715c`.
- Built offline in the Nix development shell with a cached, pinned `.terminal-renderer-release` publication.
- `check-apk.py --product-renderer` passed against that publication. This compares the renderer receipt, native libraries, and notices; its [documented limits](APK-CHECK.md) apply. It does not prove build provenance or runtime rendering.
- Fresh API 36 x86_64 emulator, Android build `BE2A.250530.026.D1`; Core `hc 0.1.23`; disposable NixOS OpenSSH guest. The replay verified private user, mount, PID, and network namespaces, fresh procfs and `/tmp`, loopback only with no routes, and ownership of its private ADB listener. Emulator `emulator-5690` used private ADB port 20738 and reverse port 22222. No real host, device, or credential was used.

## Procedure and observations

1. Adapt scratch copies of the [W01 Android/Core replay](../w01/android-core/README.md) and [prior rotation recipe](saved-host-key-rotation.md). The guest creates and reports independent disposable RSA host keys A and B on its serial console, retains the same `authorized_keys`, and has guest-only services to switch the RSA host key and restart OpenSSH. The client uses strict host-key checking for provisioning; the test does not relax Kelpi pinning. The scratch UI driver enters the long A key in 100-character chunks because one `adb input text` invocation truncated it in this environment.
2. Start one nonroot Core shell. In the ordinary launcher, enter the serial-derived A public key, compare its displayed fingerprint to `ssh-keygen -lf`, generate a client key in Kelpi, authorize its public half, and use **Save & Connect**. Kelpi listed exactly `t1`; the guest's OpenSSH log recorded acceptance of the Kelpi-generated client key. Core reported the shell live with PID `827`.
3. Force-stop and cold-launch Kelpi. Without editing the profile, **Connect** listed `t1` again; Core still reported PID `827`. Disconnect Kelpi.
4. Switch the same guest endpoint to B without changing client authorization. Independently compare the served RSA key bytes from `ssh-keyscan` to the guest-console B public key; both scan results matched. This scan is a consistency check, not the source of trust. A fingerprint was `SHA256:oBliDlns/er9llDTVtVyl6URGrh9jz9uTxSUYa/4Yuk`; B fingerprint was `SHA256:drnjCb/1YsPrwcnbfK76GjQUAq/TjuJRn65xXoGRXec`.
5. Using strict B-pinned provisioning SSH, take a guest `journalctl -u sshd.service -n 0 --show-cursor` cursor after the scan and before the app attempt. Tap **Connect** on the unchanged saved profile. Kelpi displayed **SSH host key changed. Connection blocked. Verify the saved fingerprint through a trusted channel.** Retrieve the log using a subsequent B-pinned provisioning connection, excluding that retrieval connection and everything after its `Connection from` line. The intervening app window had **one incoming connection, zero `Accepted` entries, and zero `Starting session` entries**. This is server-log evidence, not a packet capture.
6. Restore A, again without editing the profile. **Connect** listed `t1`; a new A-side journal window recorded `Accepted publickey for w01` matching Kelpi's generated client-key fingerprint. Core still reported `t1` live with PID `827`.

The focused B log assertion depends on verbose OpenSSH connection, acceptance, and session logging. The provisioning connection used to retrieve the journal is outside the asserted window. The check does not infer zero authentication merely from the UI error.

## Commands and scratch adaptation

[Prepare the pinned production renderer](../s04-view/README.md#prepare-the-production-renderer). From the candidate root, with the SDK terms accepted and the documented inputs cached:

```sh
nix develop --offline --command bash -c '
  ./gradlew --offline :app:assembleDebug &&
  python3 -B docs/evidence/r01/check-apk.py \
    --aapt2 "$ANDROID_HOME/build-tools/36.0.0/aapt2" \
    --product-renderer .terminal-renderer-release app/build/outputs/apk/debug/app-debug.apk &&
  sha256sum app/build/outputs/apk/debug/app-debug.apk'
```

The untracked replay adaptation copied `replay.sh`, `guest.nix`, `ui.py`, and `vm-quit.py` from `docs/evidence/w01/android-core/`, added guest rotation and restore services and UI checks for cold reconnect and the warning, and preserved the W01 namespace entry and cleanup guards. The replay generates a fresh provisioning key and guest on each attempt. Its bounded guest build uses no substitutes or remote builders. Its B log uses a journal cursor and excludes the later retrieval connection as described above. Adapt and review these steps afresh rather than treating the ignored files as a durable supported test harness.

The passing invocation, from the candidate root, was:

```sh
GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.hooksPath GIT_CONFIG_VALUE_0=/dev/null \
W01_NIXPKGS=/nix/store/k4kd569zprh4iiyhjdj9dr75q4c76nia-agx186f1zsr1bwdq57bf1mcz1x4nr7x7-source \
W01_CORE=/nix/store/2k6wivdphwnlliai1df0csgx96syiljw-herdr-core-0.1.23 \
W01_EMULATOR=/nix/store/7dmnnlj1wsc78fwmirdr7vzr2l4hrxwy-android-sdk-emulator-37.3.9/libexec/android-sdk/emulator/emulator \
W01_IMAGE=/nix/store/3x7d9bx21ir9pm8hq7m4w0x1fiz4k4sv-androidsdk/libexec/android-sdk/system-images/android-36/default/x86_64 \
W01_APK_SHA256=d3a96599644d5e58696c1c2b608e27f98cc4ddb953181ed2f94dc6f3adfa715c \
nix develop --offline --command bash app/build/rotation-scratch/replay.sh app/build/outputs/apk/debug/app-debug.apk
```

## Teardown and limits

The passing replay disconnected and uninstalled the app, removed the private reverse, killed the test shell, and received `{"stopped":true}` from Core. It stopped the emulator and guest, then inspected the private namespace: no remaining processes or TCP listeners. Its outer trap removed the owned scratch, including guest disk, private keys, and raw logs. Nix guest build outputs, containing the disposable provisioning **public** key, may remain in the store.

Earlier attempts were not product passes. One guest setup initially failed before the host key appeared; two attempts exposed truncation of a long key during UI entry; another compared two scan lines as one string; another displayed the banner but failed to obtain the expected serial log evidence. In two failed attempts, the namespace cleanup inspection found one remaining process and reported cleanup failure; PID 1 exit was the documented fallback, and the owned scratch removal passed. The identity and post-exit status of those two processes were not independently recorded, so cleanup for those attempts is not claimed as an inspected pass. The later passing attempts each reported a clean namespace inspection and scratch removal.
