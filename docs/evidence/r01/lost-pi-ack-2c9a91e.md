# R01 candidate: lost Pi acknowledgment on API 36

**Pass for one manual-reconnect safety check**, not full R01 acceptance. The ordinary candidate displayed an unknown send outcome after the first Pi acceptance acknowledgment was deliberately dropped. One explicit **Reconnect** recovered the exact stopped answer without another user Send. The observed model and Pi execution counts stayed at one. Those counts do **not** prove that the client made zero repeat wire submissions; this run did not capture or count prompt-submission frames on the wire.

## Artifact and boundary

The lease used the [ordinary debug APK from the saved-host rotation check](saved-host-key-rotation-2c9a91e.md), built at `2c9a91ea66495d5f3d13e329e21f07b28b1b1061`. Its SHA-256 was `d3a96599644d5e58696c1c2b608e27f98cc4ddb953181ed2f94dc6f3adfa715c` before and after copying into the lease.

The W01 replay used API 36 x86_64 build `BE2A.250530.026.D1`, emulator 37.3.9, Core 0.1.23, Herdr App 0.1.21, Pi 1.10.0 and the synthetic loopback model. It verified private user, network, PID and mount namespaces, private procfs and `/tmp`, loopback-only networking with no routes, its own ADB listener, the fresh emulator and host fingerprint. It used a disposable guest and fresh credentials, not a real device, host or model service. The local Nix daemon was used to build the guest with substitutes and remote builders disabled, as in the W01 prerequisites.

## Procedure and observations

The run adapted the retained [lost-ack API 26 recipe](lost-pi-ack-api26.md) to the stock API 36 W01 launcher, leaving its isolation and cleanup guards intact. The guest-only bridge copy intercepted the actual `accepted` frame for the armed prompt after the bridge's ownership and context checks. It destroyed the subscriber socket and returned before either socket writer. The relay was not instructed to cut SSH. The hook recorded zero bytes written to that subscriber socket at interception and close; this is evidence about the dropped **acknowledgment**, not evidence that no subsequent prompt submission crossed the wire.

- While the model was held, Kelpi showed **Connected**, the selected `t2`, **Send outcome unknown** and **Reconnect**. The guest audit showed one drop and one close, with zero subscriber bytes at each point; Pi recorded one structured prompt, and the model logged one matching request with one marker occurrence. There was no assistant entry.
- After releasing the model, Pi recorded one stopped answer and Kelpi still showed the unknown outcome. The driver tapped **Reconnect** once. Kelpi showed **Checking response…**, then **Response finished**, the exact marker-specific answer and **Response completeness is unknown.** The audit then showed one status request and one settled send.
- Six seconds later the exact answer remained visible. The model still had one matching request, Pi one prompt and one stopped assistant entry. All samples matched the live terminal, Pi PID and start ticks, session header and prompt entry. The recorded authenticated Core connection matched the original at each sample. Android PID was unchanged.

These observations do not establish automatic turn recovery, no duplicate wire submissions, behavior after process replacement, general response completeness, physical-device behavior, signed-release behavior or full R01 readiness.

## Commands and cleanup

The preflight used `sha256sum` on the candidate APK and API 36 `system.img`, `unshare -Urn true`, `python3 -m py_compile` on the adapted fixture and `bash -n` on the scenario. With the nine W01 paths from [its prerequisites](../w01/stale-send/README.md), `W01_APK_SHA256` set to the candidate digest, and a temporary `core.hooksPath` override to avoid changing shared Git hooks, the lease ran:

```sh
nix develop --offline --command bash docs/evidence/w01/stale-send/replay.sh \
  "$PWD/../kelpi.r01-candidate-saved-host-rotation/app/build/outputs/apk/debug/app-debug.apk" review
```

The run used the historical manual recipe's temporary scenario and guest hook. Stock `review` without these adaptations runs a different SSH-cut test. The tracked fixture and scenario were restored after the run.

The lease exited 0. App uninstall and fixture stop succeeded; it reported `NAMESPACE CLEANUP PASS` with no remaining namespace processes or TCP listeners and `SCRATCH CLEANUP PASS`. No raw UI dumps, keys, session files or bridge frames were retained.

## Rerun with disposable script copies

Set `CANDIDATE_APK` to the saved APK with the recorded SHA-256. Realize the W01 prerequisites locally and review the Android SDK terms, then run the following in a fresh shell. It copies only the replay inputs into an owned directory inside this checkout, applies the historical hook and scenario to those copies, and removes the directory on exit. It keeps the API 36 launcher unchanged. The replay itself creates and removes its separate private lease scratch. Inspect both cleanup results and discard the lease after any failure.

```bash
set -Eeuo pipefail
export W01_NIXPKGS=/nix/store/k4kd569zprh4iiyhjdj9dr75q4c76nia-agx186f1zsr1bwdq57bf1mcz1x4nr7x7-source
export W01_CORE=/nix/store/2k6wivdphwnlliai1df0csgx96syiljw-herdr-core-0.1.23
export W01_HERDR=/nix/store/2mjqsa7ksv1y9gl8xx4x3qqn1wyn19yn-herdr-desktop-0.1.21
export W01_PI=/nix/store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0
export W01_PYTHON=/nix/store/9qkpw9669q6w9nl6bmh2k35nq76i52nf-python3-3.13.18
export W01_XVFB=/nix/store/l6m31fblckwsq4nbqpcwq23zhw8alga2-xvfb-21.1.25
export W01_MESA=/nix/store/x1yrdhwasbwp1m6f02m4s6hy3nj4znkl-mesa-26.3.2
export W01_EMULATOR=/nix/store/7dmnnlj1wsc78fwmirdr7vzr2l4hrxwy-android-sdk-emulator-37.3.9/libexec/android-sdk/emulator/emulator
export W01_IMAGE=/nix/store/3x7d9bx21ir9pm8hq7m4w0x1fiz4k4sv-androidsdk/libexec/android-sdk/system-images/android-36/default/x86_64
export W01_APK_SHA256=d3a96599644d5e58696c1c2b608e27f98cc4ddb953181ed2f94dc6f3adfa715c
apk=$(realpath "${CANDIDATE_APK:?Set CANDIDATE_APK to the recorded APK}")
printf '%s  %s\n' "$W01_APK_SHA256" "$apk" | sha256sum -c
printf '%s  %s\n' e4a0d85f11c5996ff3eded87800ac55a441829fb193502841ea128af82027d86 "$W01_IMAGE/system.img" | sha256sum -c
mkdir -p .audit
work=$(mktemp -d "$PWD/.audit/lost-ack-scripts.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
cp --parents docs/evidence/w01/stale-send/{replay.sh,guest.nix,ui.py,vm-quit.py,fixture.py,model.py} \
  docs/evidence/s04-view/fixture.py docs/evidence/r01/reconnect/{scenario.sh,relay.py,review.py} \
  host/pi/kelpi-bridge.ts "$work/"
python3 - "$work" <<'PY'
import sys
from pathlib import Path
root = Path(sys.argv[1])
recipe = Path('docs/evidence/r01/lost-pi-ack-api26.md').read_text()
fixture = root / 'docs/evidence/w01/stale-send/fixture.py'
source = fixture.read_text()
hook = recipe.split('### Guest-only hook', 1)[1].split('```python\n', 1)[1].split('\n```', 1)[0]
anchor = "        history = cwd / 'session.jsonl'"
assert source.count(anchor) == 1
source = source.replace(anchor, hook + '\n' + anchor)
anchor = "'-e', os.environ['STALE_BRIDGE'])"
assert source.count(anchor) == 1
fixture.write_text(source.replace(anchor, "'-e', str(bridge))"))
scenario = recipe.split('### One visible turn', 1)[1].split('```bash\n', 1)[1].split('\n```', 1)[0]
(root / 'docs/evidence/r01/reconnect/scenario.sh').write_text(scenario + '\n')
PY
python3 -B -c 'import ast, pathlib, sys; ast.parse(pathlib.Path(sys.argv[1]).read_text())' "$work/docs/evidence/w01/stale-send/fixture.py"
bash -n "$work/docs/evidence/r01/reconnect/scenario.sh"
export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.hooksPath GIT_CONFIG_VALUE_0=/dev/null
nix develop --offline --command bash "$work/docs/evidence/w01/stale-send/replay.sh" "$apk" review
```

The hook's four source anchors are checked for uniqueness when the guest starts. The scenario checks the unchanged connection record, live Pi identity and counts at held, stopped, recovered and final checkpoints, taps **Reconnect** once and never creates the relay's `cut` file. It checks the exact answer, selected terminal and connected state after recovery and after six seconds. It does not instrument prompt-submission frames.
