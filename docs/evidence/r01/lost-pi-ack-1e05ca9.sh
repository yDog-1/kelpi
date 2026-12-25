#!/usr/bin/env bash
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
export W01_APK_SHA256=778c9751a9d65992982b411de387f1af2dc40ab981ed3ed6eb9425eed7e4d0b6
apk=$(realpath app/build/outputs/apk/debug/app-debug.apk)
printf '%s  %s\n' "$W01_APK_SHA256" "$apk" | sha256sum -c
printf '%s  %s\n' e4a0d85f11c5996ff3eded87800ac55a441829fb193502841ea128af82027d86 "$W01_IMAGE/system.img" | sha256sum -c
unshare -Urn true
mkdir -p .audit
work=$(mktemp -d "$PWD/.audit/lost-ack-scripts.XXXXXXXX")
trap 'rm -rf -- "$work"; test ! -e "$work" && echo SCRIPT_CLEANUP_PASS' EXIT
cp --parents docs/evidence/w01/stale-send/{replay.sh,guest.nix,ui.py,vm-quit.py,fixture.py,model.py} docs/evidence/s04-view/fixture.py docs/evidence/r01/reconnect/{scenario.sh,relay.py,review.py} host/pi/kelpi-bridge.ts "$work/"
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
bridge = root / 'host/pi/kelpi-bridge.ts'
s = bridge.read_text()
anchor = '        if (request.op === "identity") {'
assert s.count(anchor) == 1
s = s.replace(anchor, '''        if (request.op === "prompt-v4" || request.op === "status") {
          appendFileSync("/home/w01/.w01-stale-send/request-ops", request.op + "\\n");
        }
''' + anchor)
# The guest hook adds appendFileSync to the import after reading this source.
bridge.write_text(s)
scenario = recipe.split('### One visible turn', 1)[1].split('```bash\n', 1)[1].split('\n```', 1)[0]
anchor = "events = list(map(json.loads, Path('audit').read_text().splitlines()))"
assert scenario.count(anchor) == 1
scenario = scenario.replace(anchor, anchor + '''
ops = Path('request-ops').read_text().splitlines()
print(stage, 'bridge request ops', ops)
assert ops == (['prompt-v4', 'status'] if stage in ('recovered','final') else ['prompt-v4'])''')
(root / 'docs/evidence/r01/reconnect/scenario.sh').write_text(scenario + '\n')
PY
python3 -B -c 'import ast,pathlib,sys; ast.parse(pathlib.Path(sys.argv[1]).read_text())' "$work/docs/evidence/w01/stale-send/fixture.py"
bash -n "$work/docs/evidence/r01/reconnect/scenario.sh"
export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.hooksPath GIT_CONFIG_VALUE_0=/dev/null
nix develop --offline --command bash "$work/docs/evidence/w01/stale-send/replay.sh" "$apk" review
