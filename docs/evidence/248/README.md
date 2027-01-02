# Verify image input through the ordinary Android app

**Paste text** offers **Choose image** only after verification of the selected Pi's installed bridge. The Android system picker grants access to the selected file only. Use a metadata-free, non-interlaced 8-bit RGB/RGBA PNG no larger than 40 KiB or 1,024 pixels on either side. **Send image** submits the original PNG and optional caption to that Pi, not to its PTY. If the receipt is lost, check the original Pi; Kelpi does not retry or paste the caption by itself. The ordinary text draft is separate from the caption.

## Run the isolated replay

Use the [W01 replay inputs](../android-replay/inputs.sh) and a licensed SDK with an API 36 Google APIs image. If those pinned SDK paths are unavailable, point `W01_SDK` and `W01_IMAGE` at the corresponding local Nix store paths. Run as an unprivileged user on x86-64 Linux with KVM. Build the [ordinary renderer-enabled APK](../r01/APK-CHECK.md), not the fixture APK.

```bash
source docs/evidence/android-replay/inputs.sh
load_replay_inputs
apk=app/build/outputs/apk/debug/app-debug.apk
export ANDROID_HOME="$W01_SDK" W01_APK_SHA256="$(sha256sum < "$apk" | cut -d' ' -f1)"
python3 -IB docs/evidence/r01/check-apk.py "$apk" --release --aapt2 "$ANDROID_HOME/build-tools/36.0.0/aapt2"
bash docs/evidence/w01/stale-send/replay.sh "$apk" image
```

The replay uses a private ADB server, a disposable API 36 emulator and a loopback-only SSH/Core guest. It configures a saved host from the app, with public-key authentication and a pinned host key. The picker sees one synthetic 1×1 PNG. No personal media or external model provider is used. The installed bridge's input validation is reused from [#247](https://github.com/yDog-1/kelpi/issues/247); the test guest only alters an advertised schema, delays a prepare reply, drops a receipt, and counts payload frames. The loopback model records separately which target received a request.

- **Alpha:** cancel, remove, reopen, then return a picker result after the selected Pi is moved out of its Space. Expect 0 image frames and 0 model requests.
- **Plain / Wrong:** wait for the composer's unavailable result after discovery, and verify the guest advertised no image capability or the mismatched schema. Expect no image action and 0/0 each.
- **Beta:** open the exact pane-map row and explicitly send the PNG and `SyntheticCaption248`. Expect 1/1 with the exact PNG and caption.
- **Lost:** drop the receipt. Expect an unconfirmed result, a disabled **Send image** action, and 1/1, unchanged after reconnect and reopen.
- **Slow:** disconnect the Core session after prepare but before admission. Expect 0/0.
- **Raw:** independent ordinary text paste against a raw PTY; expect zero bytes after cancel and one exact bracketed paste with no trailing Enter after **Paste**.

The JVM tests cover stale picker results and draft preservation, exact-pane replacement between prepare and admission even when Space membership survives, and same-channel confirmation and receipt binding. The ordinary APK packaging check independently rejects fixture activities and classes. Physical-device and production-host validation are separate and not established by this replay.
