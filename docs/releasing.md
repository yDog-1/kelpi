# Distribute a release APK

Push an annotated `vMAJOR.MINOR.PATCH` tag to start the **Release APK** workflow. It builds and publishes a signed GitHub prerelease when the tagged commit is in the canonical repository's `main` history. See the [compatibility notes](compatibility.md) for tested configurations and limitations.

## Prepare the release

1. Review the [Android SDK license](https://developer.android.com/studio/terms). The owner must approve its use on the hosted build runner before the workflow installs or uses the SDK.
2. Select a commit on canonical `main` that already contains the release workflow. Record its full SHA and the exact version tag. Check that the app's version name matches the tag and that the version code permits upgrades.
3. Review the compatibility notes and scope for that commit. For an unsigned rehearsal, prepare the pinned release renderer publication using the [bootstrap instructions](evidence/s04-view/README.md#prepare-the-production-renderer), then run `./gradlew :app:assembleRelease :app:lintRelease`. The renderer's `--release` selects an AAR variant and does not sign the APK. Check the unsigned APK with the [product renderer checker](evidence/r01/APK-CHECK.md#check-the-product-renderer). Do not push a tag for a rehearsal.

## Configure signing

Before adding secrets, configure the `release` environment to allow selected **tags**, not branches. Add a tag rule for `v*`. The workflow checks the exact version format and `main` ancestry. Require an environment reviewer where GitHub supports it. Before approving, confirm that the run's tag and commit match the approved release.

Use a repository tag ruleset to restrict creating release tags to authorized releasers and to prevent moving or deleting them. The tagged commit supplies the workflow code, so do not rely on its ancestry check alone to protect the signing secrets. Repository setting changes need separate authorization.

Keep the original password-protected keystore and its passwords in the password manager. Confirm you can recover both if you lose access to the signing machine. Before the first release, recover a copy and compare its certificate SHA-256 fingerprint with the expected signer. The CI copy is not a backup.

In the `release` environment, configure these dedicated secrets through GitHub's secret entry interface:

- `ANDROID_KEYSTORE_BASE64`: base64 encoding of the keystore file.
- `ANDROID_KEYSTORE_PASSWORD`: keystore password.
- `ANDROID_KEY_ALIAS`: signing key alias.
- `ANDROID_KEY_PASSWORD`: signing key password.

Set the public environment variable `ANDROID_SIGNER_SHA256` to the approved signing certificate's SHA-256 fingerprint in lowercase hexadecimal without separators. Check the fingerprint against the independently retained certificate record.

Base64 is not encryption. Do not put the keystore, passwords, or base64 data in chat, command-line arguments, or Git. Scripts that handle secrets must pass them through the receiving tool's supported secret boundary, such as a protected file or environment variable, rather than command-line arguments. Do not print secrets in logs.

## Start the release

Before pushing the tag, complete the [R01 public release checks](roadmap.md#r01-public-release-checks) for the candidate. Use an installable ordinary debug APK from the candidate commit for the smoke check. The unsigned release rehearsal APK is for build and packaging checks. Confirm that the [compatibility notes](compatibility.md) list only verified capabilities as supported.

The [physical-device check table](evidence/r01/physical-device-check.md) records keyboard and resume results against one exact APK. It supplements R01. The pinned PR APK is for internal verification only, not the release candidate.

A tag push starts the release. Obtain explicit authorization to push the exact tag and publish the APK before pushing. Create an annotated tag at the approved commit, then push only that tag to the canonical repository. Do not move or replace an existing tag.

The workflow builds the tagged commit with the pinned production renderer and checks the unsigned APK with the same product renderer checker used for PR debug APKs. It stages `kelpi-bridge-${tag}.ts` directly from that commit. The release APK contains `assets/pi-release.json`, not the extension itself. The JSON records the exact tag-specific GitHub asset URL, SHA-256, and wire capabilities. The unsigned staging check compares that metadata with the staged file; PR CI rehearses it without publishing, including a tampered-file rejection. Debug APKs do not advertise a release asset, and PR CI does not use release signing material.

To rehearse the pair locally from a clean checkout, set `tag` to the APK's `vMAJOR.MINOR.PATCH` version and run `python3 scripts/stage-pi-release.py "$tag" /path/to/new-staging-dir --apk app/build/outputs/apk/release/app-release-unsigned.apk`. This reads the extension from `HEAD`; no Git tag needs to exist.

The protected release job signs the APK, verifies its signer, and attaches `kelpi-${tag}.apk` and `kelpi-bridge-${tag}.ts` to a draft prerelease. It does not upload the signed APK as an Actions artifact. The release notes include both asset digests and the signer fingerprint. The job downloads and checks both assets before and after publication. Do not edit the tag, release, or assets while the run is in progress. Do not replace assets or move a published tag; use a new version for corrections.

The workflow stops if a release or draft for the tag already exists. If the run fails, check whether the draft is still private or the prerelease is already live. If it is live, independently download and verify the asset. Do not rerun to replace it. Obtain the owner's authorization before publishing a remaining draft or issuing a corrective release.

## Verify the downloaded APK

Download `kelpi-${tag}.apk` and the recorded digest and signer fingerprint from the GitHub Release. Compare the recorded fingerprint with the independently trusted `ANDROID_SIGNER_SHA256`, not only with another value from the release. On a machine with Android SDK Build Tools and Platform Tools installed, set `tag` to the exact release tag, such as `tag=v0.3.0`. Run the following commands from the directory containing the downloaded APK:

1. Run `sha256sum "kelpi-${tag}.apk"` and compare the result with the recorded release digest.
2. Run `apksigner verify --verbose --print-certs "kelpi-${tag}.apk"`. Confirm verification succeeds and the signer certificate SHA-256 fingerprint matches the trusted fingerprint, ignoring colons and letter case in the displayed output.
3. Start a dedicated, clean API 36 x86_64 Android Virtual Device. Set `SERIAL` to its serial from `adb devices`. Run `adb -s "$SERIAL" install "kelpi-${tag}.apk"` and confirm installation succeeds. Do not uninstall an existing copy to resolve a signature mismatch.
4. Open **Kelpi** from the ordinary launcher and confirm the SSH setup screen appears. Use `adb -s "$SERIAL" shell dumpsys package jp.ydog.kelpi` to verify the installed package, version name, and version code.

API 36 installation does not establish API 26 behavior. Test API 26 separately when claiming support for the signed release. See the [R03 verification record](evidence/r03/README.md) for the signed v0.1.0 asset and the [compatibility notes](compatibility.md) for the earlier debug APK results.
