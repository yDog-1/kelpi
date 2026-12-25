# Ordinary APK inspection

`check-apk.py` inspects a local APK without installing it. It uses Python 3 and Android SDK build-tools 36.0.0 `aapt2` and `dexdump`. Both tools must be in the same directory when you pass an `--aapt2` path. Otherwise, put both tools on `PATH`.

The checker reads the APK's binary manifest through AAPT2. It checks the package, launchable activity, absence of instrumentation, and an explicit `android:allowBackup="false"` on the manifest's application element. It resolves application and component class names against the package before checking for known fixture components. This is a check of the AAPT2 dump for local build artifacts, not a general binary XML validator.

```sh
AAPT2="$ANDROID_HOME/build-tools/36.0.0/aapt2"
python3 -B docs/evidence/r01/check-apk.py --aapt2 "$AAPT2" app/build/outputs/apk/debug/app-debug.apk
python3 -B docs/evidence/r01/check-apk.py --aapt2 "$AAPT2" --release app/build/outputs/apk/release/app-release-unsigned.apk
python3 -B docs/evidence/r01/test-apk.py --aapt2 "$AAPT2" \
  --android-jar "$ANDROID_HOME/platforms/android-36/android.jar" \
  "$DEBUG_APK" "$RELEASE_APK" "$S05_APK"
```

Both modes read every ZIP member to check decompression, size, and CRC. They require `classes.dex` and validate each top-level `classesN.dex` for decimal `N >= 2`, including `classes10.dex`. The checker accepts standalone little-endian DEX versions 035 and 037 through 040. It checks the magic and exact file and header sizes before asking `dexdump -c` to verify the checksum, tables, and string metadata. Both modes reject class definitions and manifest components named `ChatDriverActivity`, `DraftStoreVerifier`, or `FakeSessionClient` in their Kelpi packages. The check includes `$`-nested classes, but allows lookalikes such as `ChatDriverActivityOther`. With `--release`, the checker also rejects known S04, S05, and S06 fixture package class definitions in those DEX files. Do not use `--release` for debug.

For historical inspection without the matching AAR, pass `--renderer /path/to/expectations.json`. Supply the expected ABI names and notice SHA-256 values from the renderer publication's authoritative pins, for example `{"abis": ["arm64-v8a", "x86_64"], "notices": {"LICENSE.txt": "<sha256>"}}`. The ABI list is exact for `libjni_cb_term.so`; every named notice must match its hash. The example is a format illustration, not the project's renderer pin. This avoids copying renderer dependency pins here. The historical mode does not compare native binaries to their publication.

## Check the product renderer

Pass `--product-renderer` with the release renderer publication produced by the [renderer bootstrap](../s04-view/README.md#opt-in-to-production-packaging). Use the publication that built the APK. The flag is independent of `--release`, which also rejects known fixture package classes when inspecting a release build. Do not combine `--product-renderer` with `--renderer`.

```sh
AAPT2="$ANDROID_HOME/build-tools/36.0.0/aapt2"
python3 -B docs/evidence/r01/check-apk.py --aapt2 "$AAPT2" \
  --product-renderer .terminal-renderer-release app/build/outputs/apk/debug/app-debug.apk
python3 -B docs/evidence/r01/check-apk.py --aapt2 "$AAPT2" --release \
  --product-renderer .terminal-renderer-release app/build/outputs/apk/release/app-release-unsigned.apk
```

The checker requires a release receipt that records the repository-pinned engine commit and patched tree, the `release` renderer variant, and the SHA-256 of `termlib.aar`. It requires exactly the four supported renderer ABIs in both archives, compares each native library byte for byte, and checks all three renderer notices against the repository pins. A matching receipt and AAR do not establish where the AAR was built: use the trusted pinned-source bootstrap. The check does not sign the APK or exercise the Android renderer.

## Inspection limits and regression controls

The checker searches individual DEX strings for the known S05 key filename. It searches those strings and the uncompressed bytes of every other ZIP member for PEM private-key headers followed by at least 32 base64 characters. `--forbid-literal` searches the same strings and bytes for each supplied marker without printing marker values. Choose markers that cannot occur legitimately.

A pass does not prove the absence of credentials, configuration, injected code, or fixture code. The checker does not decode nested archives, join split strings, inspect arbitrary code formats, verify APK signatures, or prove installability. Inspect provenance, signing, dependency inputs, and runtime behavior separately. This is not an R01 end-to-end release verification.

The checker validates the package name, not the package version. Record the version separately from the APK manifest when identifying an artifact.

Run the product renderer controls with `APK` set to an APK that passes `--product-renderer` and its matching release publication:

```sh
python3 -B docs/evidence/r01/test-product-renderer-apk.py --aapt2 "$AAPT2" \
  --product-renderer .terminal-renderer-release "$APK"
```

The controls keep the original APK and publication unchanged. They rewrite temporary copies to check that renderer, notice, and receipt mismatches are rejected. The controls passed against the [renderer-enabled debug APK from `5cb4094`](foreground-5cb4094.md) and its matching publication. A separately built renderer-free [reconnect test APK](automatic-ssh-reconnect.md) (SHA-256 `a62008ef4b1beb8ee1772621f61ca05a42f3c57746a3232017471c4c46a1e51c`) passed historical inspection and failed the product check with missing native libraries and notices.

Set `DEBUG_APK` and `RELEASE_APK` to ordinary APKs and `S05_APK` to the S05 fixture APK before running the test command. The test script uses AAPT2 to link temporary binary manifest controls against `--android-jar`. It also uses D8 to generate DEX controls for fixture class families and lookalikes. It repacks copies of the supplied APKs to test those controls, DEX tampering, `classes10.dex`, the PEM pattern, and ZIP corruption. The S05 negative control must fail on a fixture class, not just on its package. The script does not modify, install, or launch the supplied APKs.
