# R01 physical-device check

Use one ordinary, renderer-enabled debug APK for the short physical-device check in [#198](https://github.com/yDog-1/kelpi/issues/198). No physical-device checks have run on the APK below.

## Pinned APK for internal verification

| Field | Value |
| --- | --- |
| APK | `app-debug.apk`, ordinary debug build with the production renderer |
| CI source | [PR #197](https://github.com/yDog-1/kelpi/pull/197), [run 51940793590](https://github.com/yDog-1/kelpi/actions/runs/51940793590), [artifact 17909750868](https://github.com/yDog-1/kelpi/actions/runs/51940793590/artifacts/17909750868) (`kelpi-pr-197-debug`) |
| Built checkout | `a2d94a4a1cbb618f500123bf3267b8f0e674b0d1` |
| APK SHA-256 | `efcd94708a6f971102f6c86bb006fd127e0f9e7ce03b0f6264f20912a6c6ebbd` |

The [build job log](https://github.com/yDog-1/kelpi/actions/runs/51940793590/job/160590647317) shows checkout of the PR merge ref and the full commit from `git log -1 --format=%H`. The artifact metadata's head SHA identifies the PR branch, not the checkout. CI passed the product renderer check. The SHA-256 of the APK extracted by `gh run download` matched the APK digest in that log. It is not the artifact ZIP digest.

To fetch and check the same APK before installing it:

```sh
apk_dir=$(mktemp -d)
gh run download 51940793590 --repo yDog-1/kelpi --name kelpi-pr-197-debug --dir "$apk_dir"
sha256sum "$apk_dir/app-debug.apk"
```

Stop if the download fails or the digest differs. This is an internal verification APK, not a signed release APK or a pin for a future release candidate. For a release candidate, record a new pin for the exact candidate checkout and APK.

## Run the checks

Use a dedicated physical Android device and a disposable direct SSH host with test keys, a live Pi session, a second Core client, and a shell without structured chat. Use the ordinary Kelpi launcher and synthetic input. Before testing, record the date, device model, Android version and build, keyboard name and version, active input language, network and battery settings, and SSH, SDK, Core, and Pi versions. No device or host environment has been recorded for this pin.

| Check | Action and expected result | Result on pinned APK |
| --- | --- | --- |
| Chat keyboard | Open the keyboard in Pi chat and type a short draft. The composer and typed text stay visible above the keyboard. See [#112](https://github.com/yDog-1/kelpi/issues/112) for the original overlap fix. | Not run. Record the candidate result in [#198](https://github.com/yDog-1/kelpi/issues/198) or its linked device follow-up. |
| Terminal keyboard | Open the fallback shell and bring up the keyboard. The prompt and active input line stay visible while you type. Track the separate physical Japanese composition and PTY checks in [#189](https://github.com/yDog-1/kelpi/issues/189). | Not run. #189 follow-up also not run. |
| Screen off and resume | Send one unique prompt to the existing Pi, then turn the screen off and back on. Verify that Kelpi returns to the same conversation and the host records one submission. Record whether SSH stayed connected or reconnected and whether the Pi process stayed the same. Track the broader physical lifecycle checks in [#114](https://github.com/yDog-1/kelpi/issues/114). | Not run. #114 follow-up also not run. |

Record each result as **Pass**, **Fail**, or **Not run**, with the observed outcome and a link to any supporting evidence or follow-up. If setup fails, record **Not run** and the reason. Do not treat a layout pass as Japanese IME acceptance or a resume pass as proof of persistent background SSH.

## Keep the release gates

Use the [existing R01 evidence matrix](candidate-check-matrix-2c9a91e.md) to find the full smoke, host-key, storage, lost-acknowledgment, and draft checks. Its results are from other APKs and are not runs on this pin. Reuse evidence only when the same code path, build configuration, and relevant Android and host behavior apply. Record why and rerun affected checks when those conditions change.

This short table does not replace any [R01 public release checks](../../roadmap.md#r01-public-release-checks) or verify release-build behavior, signing, installation, or publication. Keep [release authorization and signed APK verification](../../releasing.md) separate.
