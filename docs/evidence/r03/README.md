# R03 signed APK distribution

For the independently downloaded v0.3.0 asset, see the [v0.3.0 verification record](v0.3.0.md). The record below covers v0.1.0.

The [public v0.1.0 prerelease](https://github.com/yDog-1/kelpi/releases/tag/v0.1.0) contains [`kelpi-v0.1.0.apk`](https://github.com/yDog-1/kelpi/releases/download/v0.1.0/kelpi-v0.1.0.apk). The [Release APK workflow run](https://github.com/yDog-1/kelpi/actions/runs/51268514523) succeeded for tag `v0.1.0` at commit `f49d0c9bbeee9c7cdfd158119a17d242511d7df1`.

## Download verification

| Field | Observed value |
| --- | --- |
| APK SHA-256 | `caef322d0b38631bada38272a81ed3399bc89c51334d1ff0d8dcd8fbd1f854f8` |
| APK signature schemes verified | v2 and v3 |
| Signer | One signer, `CN=Kelpi APK Signing` |
| Signer certificate SHA-256 | `db9e88ef3c844367581210e48b4c35387d79f98bd961f6134eff8fde2c80dad7` |
| Package | `jp.ydog.kelpi` |
| Version name and code | `0.1.0`, `1` |
| Launcher activity | `jp.ydog.kelpi.MainActivity` |

The independently downloaded APK matched the digest in the release notes. The certificate fingerprint reported by `apksigner` matched both the approved signing fingerprint and the release notes. AAPT2 read the package, version, and launcher activity from the APK.

## Device verification

The test used a new Android 16 (API 36) x86_64 emulator with the Google APIs system image, revision 7. `adb shell pm list packages` confirmed that `jp.ydog.kelpi` was absent before installation.

`adb install` returned `Success` for the same downloaded APK. `adb shell dumpsys package jp.ydog.kelpi` reported version name `0.1.0` and version code `1`. Selecting **Kelpi** in the Android launcher opened **SSH setup**. No host or credentials were entered. The test stopped the emulator and removed its virtual device afterward.

## Scope and reproduction

R03 checks the published APK, its signature, and whether it installs and launches on the tested Android configuration. It does not cover upgrades, API 26 installation, physical devices, or the signed APK's SSH, chat, terminal, and credential behavior. See the [compatibility notes](../../compatibility.md) for the separate debug APK results.

To repeat the checks with the public asset, follow [Verify the downloaded APK](../../releasing.md#verify-the-downloaded-apk). Compare the certificate fingerprint with an independently trusted record before installing the APK.
