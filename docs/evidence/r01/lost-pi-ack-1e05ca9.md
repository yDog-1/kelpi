# Lost Pi acknowledgment at 1e05ca9

## Result

On 2026-12-25 UTC, one fresh API 36 lease passed the manual reconnect check. After the guest bridge dropped the first accepted acknowledgment, Kelpi showed **Send outcome unknown**. One tap on **Reconnect** recovered the exact stopped answer. The final sample, six seconds later, still showed **Response finished** and **Response completeness is unknown.** This is not full R01 or release acceptance.

The bridge request audit recorded `prompt-v4` once before the drop and `status` once after reconnect. The sequence remained unchanged at the final sample. The loopback model recorded one matching request with one marker occurrence. Pi recorded one structured prompt and one stopped assistant answer. The same terminal, Pi process and start ticks, session header, prompt entry, authenticated Core connection record, and Android process persisted across the samples.

The audit counts complete, canonical JSON requests with version 4 that reach the instrumented bridge dispatch point. It records only the operation name, after parsing and version validation and before operation-specific checks. A `prompt-v4` count includes attempts that a later check rejects. It excludes malformed or incomplete requests, socket-limit failures, and bytes ignored after a request is handled. It is not a global wire capture and cannot rule out submissions that never reached that dispatch point.

## Artifact and boundary

- Candidate: clean tracked source at `1e05ca9e4f5571848f2bfa64babdab349502dd6e`. The build preceded all evidence edits.
- Ordinary debug APK: `jp.ydog.kelpi`, version `0.3.0`, code 3, min API 26, target API 36. SHA-256: `778c9751a9d65992982b411de387f1af2dc40ab981ed3ed6eb9425eed7e4d0b6`.
- The cached release publication was copied from `../kelpi.r01-candidate-saved-host-rotation/.terminal-renderer-release` into this worktree. Its `termlib.aar` SHA-256 was `77862d8928fb617fc8e13f991f59b3a062a4293e36fb16ee1698d73d75832d83`. The receipt named engine commit `e3f4bdc3b3b5563fee54b0eca4b50d0e611bfd07`, patched tree `9cf4d2ec32657516dcf74d0ca00b71f3fb17a59f`, and variant `release`.
- After the run, `diff -qr .terminal-renderer-release ../kelpi.required-terminal-apk-140/.terminal-renderer-release` exited 0 with no differences. A separate `diff -qr` against the actual source also exited 0; SHA-256 checks matched for all five files, including the receipt, three notices, and AAR. This confirms byte identity at comparison time, not that the requested sibling was the copy source.
- `check-apk.py --product-renderer` passed against the copied publication. It verified the target pins, receipt, exact native bytes and notices, and its ordinary debug fixture exclusions. The [inspection limits](APK-CHECK.md) apply. The receipt does not independently prove build provenance or runtime rendering.
- The lease verified private user, network, PID, and mount namespaces, private procfs and `/tmp`, loopback-only networking with no routes, and ownership of its ADB listener. It used the W01 disposable guest, fresh credentials, API 36 x86_64 image `BE2A.250530.026.D1`, emulator 37.3.9, Core 0.1.23, Herdr App 0.1.21, Pi 1.10.0, and a synthetic loopback model. No real host, service, or device was used. The local Nix daemon built the guest with substitutes and remote builders disabled.

## Build and inspection

From the candidate root, with the cached publication copied as above and the SDK terms accepted, the executed command was:

```bash
GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.hooksPath GIT_CONFIG_VALUE_0=/dev/null \
  nix develop --offline --command bash -c '
    ./gradlew --offline :app:assembleDebug &&
    python3 -B docs/evidence/r01/check-apk.py \
      --aapt2 "$ANDROID_HOME/build-tools/36.0.0/aapt2" \
      --product-renderer .terminal-renderer-release app/build/outputs/apk/debug/app-debug.apk &&
    sha256sum app/build/outputs/apk/debug/app-debug.apk'
```

The build and inspection exited 0. The checker printed the APK hash above. Gradle reported two unused-expression warnings and deprecated features. AAPT2 badging supplied the version and API values above.

## Lease and audit

The executed script was initially `.audit/run-lost-ack.sh`. Its retained copy is [lost-pi-ack-1e05ca9.sh](lost-pi-ack-1e05ca9.sh). The retained copy adds `mkdir -p .audit` before creating its temporary script directory. The original run already had that directory. The script contains the exact W01 store paths, hash checks, private hook override, preflight, scratch-copy patch, and lease command. From the candidate root, rerun it with:

```bash
bash docs/evidence/r01/lost-pi-ack-1e05ca9.sh
```

The script extracts the guest-only acknowledgment hook and visible-turn scenario from [the API 26 recipe](lost-pi-ack-api26.md). It leaves the stock API 36 launcher in place. Its extra scratch bridge edit inserts an operation-name append immediately before the identity branch, after the canonical JSON and version checks. The script asserts that the source anchor is unique. The guest hook independently asserts its four anchors. The operation audit does not change request or response bytes. The scenario asserts `['prompt-v4']` at held and stopped checkpoints and `['prompt-v4', 'status']` at recovered and final checkpoints. Stock `review` without these scratch adaptations is a different SSH-cut test.

The guest hook intercepted the real `accepted` frame after ownership and context checks, closed its subscriber socket, and returned before the socket writers. The audit recorded one drop and one close, with zero bytes written on that subscriber socket at both points. The relay was not instructed to cut SSH. The UI showed the unknown outcome while the model was held and after it stopped. After one reconnect tap, the UI showed **Checking response…**, then the exact marker-specific answer. The bridge audit recorded one settled send. The test did not send a second user prompt.

## Cleanup and limits

The lease exited 0. App uninstall and fixture stop succeeded. The replay reported `NAMESPACE CLEANUP PASS` with no remaining namespace processes or TCP listeners, and `SCRATCH CLEANUP PASS`. The script reported `SCRIPT_CLEANUP_PASS`. The private raw lease log and temporary script copies were removed. Nix guest outputs containing the disposable provisioning public key can remain in the store. The copied renderer publication and built APK remain in this worktree for inspection.

The result does not establish automatic recovery, recovery after process replacement, general response completeness, physical-device behavior, release signing, or full R01 readiness. The check did not exercise terminal rendering. No commit or release was made.
