# Distribute a release APK

Use the **Release APK** workflow to build and distribute a signed GitHub prerelease. See the [compatibility notes](compatibility.md) for tested configurations and limitations.

## Prepare the release

1. Review the [Android SDK license](https://developer.android.com/studio/terms). The owner must approve its use on the hosted build runner before the workflow installs or uses the SDK.
2. Approve a commit on the canonical repository's `main` branch. Record its full SHA and approve the exact version tag, `vMAJOR.MINOR.PATCH`.
3. Check that the app's version name and version code match the intended release and upgrade path. Review the compatibility notes and release scope for that commit.
4. Obtain the owner's explicit authorization to push the tag. Create an annotated tag at the approved commit, then push it to the canonical repository. Do not move or replace an existing tag.
5. Obtain the owner's separate authorization to publish the release. Tag authorization does not authorize publication.

A dry run does not require the tag to exist and does not push a tag. Publication requires the existing annotated tag to resolve to the approved commit. The approved commit must be on canonical `main`.

## Configure signing

In GitHub, configure the `release` environment to allow deployments from `main` only. A manual dispatch evaluates the selected workflow branch, not the tag supplied as input. Require a reviewer where GitHub supports it. Never bypass an environment gate.

Protect release tags from updates and deletions with a repository tag ruleset. The workflow checks the tag before and after publication, but those checks do not prevent another writer from moving it between checks. Repository setting changes need separate authorization.

Keep the original password-protected keystore and its passwords in the password manager. Confirm you can recover both if you lose access to the signing machine. Before the first release, recover a copy and compare its certificate SHA-256 fingerprint with the expected signer. The CI copy is not a backup.

In the `release` environment, configure these dedicated secrets through GitHub's secret entry interface:

- `ANDROID_KEYSTORE_BASE64`: base64 encoding of the keystore file.
- `ANDROID_KEYSTORE_PASSWORD`: keystore password.
- `ANDROID_KEY_ALIAS`: signing key alias.
- `ANDROID_KEY_PASSWORD`: signing key password.

Set the public environment variable `ANDROID_SIGNER_SHA256` to the approved signing certificate's SHA-256 fingerprint in lowercase hexadecimal without separators. Check the fingerprint against the independently retained certificate record.

Base64 is not encryption. Do not put the keystore, passwords, or base64 data in chat, command-line arguments, or Git. Scripts that handle secrets must pass them through the receiving tool's supported secret boundary, such as a protected file or environment variable, rather than command-line arguments. Do not print secrets in logs.

## Run the release workflow

Run `release-apk.yml` manually with the workflow branch set to canonical `main`. Supply these inputs:

- `tag`: the exact approved `vMAJOR.MINOR.PATCH` tag.
- `commit`: the full approved main commit SHA.
- `publish`: a boolean that defaults to `false`.

Run with `publish=false` first. The dry run builds an unsigned APK with the production terminal renderer. It does not use signing secrets or push a tag. Inspect the workflow result before requesting publication.

After the owner authorizes publication, run the workflow with the same approved tag and commit and `publish=true`. The protected release job signs the APK, verifies its signer, and attaches `kelpi-${tag}.apk` to a draft prerelease. It does not upload the signed APK as an Actions artifact. The release notes include the APK SHA-256 digest and signer fingerprint. The job downloads and checks the asset before and after publication. Do not edit the tag, release, or assets while the run is in progress.

The workflow stops if a release or draft for the tag already exists. If the run fails, check whether the draft is still private or the prerelease is already live. If it is live, independently download and verify the asset. Do not rerun to replace it. Obtain the owner's authorization before publishing a remaining draft or issuing a corrective release.

## Verify the downloaded APK

Download `kelpi-${tag}.apk` and the recorded digest and signer fingerprint from the GitHub Release. Compare the recorded fingerprint with the independently trusted `ANDROID_SIGNER_SHA256`, not only with another value from the release. On a machine with Android SDK Build Tools and Platform Tools installed:

1. Run `sha256sum kelpi-${tag}.apk` and compare the result with the recorded release digest.
2. Run `apksigner verify --verbose --print-certs kelpi-${tag}.apk`. Confirm verification succeeds and the signer certificate SHA-256 fingerprint matches the trusted fingerprint, ignoring colons and letter case in the displayed output.
3. Start a dedicated, clean API 36 x86_64 Android Virtual Device. Run `adb -s "$SERIAL" install kelpi-${tag}.apk` for the assigned emulator and confirm installation succeeds. Do not uninstall an existing copy to resolve a signature mismatch.
4. Open **Kelpi** from the ordinary launcher and confirm the SSH setup screen appears. Use `adb -s "$SERIAL" shell dumpsys package jp.ydog.kelpi` to verify the installed package, version name, and version code.

API 36 installation does not establish API 26 behavior. Test API 26 separately when claiming support for the signed release. The [compatibility notes](compatibility.md) describe earlier debug APK results and their limits; they do not verify this signed asset.
