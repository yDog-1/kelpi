#!/usr/bin/env bash
set -euo pipefail
umask 077
[[ $EUID != 0 ]] || { echo 'Run this permission regression as an unprivileged user' >&2; exit 2; }
src=$(dirname "$(readlink -f "$0")")
work=$(mktemp -d)
trap 'chmod u+w -- "$work/repo/docs/evidence/170/replacement/fixture" "$work/repo/docs/evidence/170/replacement/fixture/nested" "$work/scratch/fixture" "$work/scratch/fixture/nested" 2>/dev/null || :; rm -rf -- "$work"' EXIT
repo=$work/repo
fixture=$repo/docs/evidence/170/replacement
mkdir -p "$fixture/fixture/nested" "$repo/docs/evidence/android-replay" "$repo/docs/evidence/w01/stale-send" "$repo/host/pi" "$work/bin"
cp "$src"/{run.sh,guest.nix,inner.sh,setup_ui.py,drive.py} "$fixture/"
touch "$repo/docs/evidence/android-replay/lease.sh" "$repo/docs/evidence/w01/stale-send/vm-quit.py" "$repo/host/pi/kelpi-bridge.ts"
cat > "$repo/docs/evidence/android-replay/inputs.sh" <<'STUB'
load_replay_inputs() {
  for input in NIXPKGS CORE HERDR PI PYTHON XVFB MESA SDK EMULATOR IMAGE; do
    printf -v "W01_$input" '%s' /unused
  done
}
STUB
printf 'fixture marker\n' > "$fixture/fixture/nested/marker"
chmod a-w -- "$fixture/fixture" "$fixture/fixture/nested" "$fixture/fixture/nested/marker"
cat > "$work/bin/mktemp" <<'STUB'
#!/usr/bin/env bash
set -e
mkdir -- "$TEST_SCRATCH"
printf '%s\n' "$TEST_SCRATCH"
STUB
cat > "$work/bin/nix" <<'STUB'
#!/usr/bin/env bash
[[ $(<fixture/nested/marker) == 'fixture marker' ]] || exit 99
echo 'Build stopped after fixture staging'
exit 17
STUB
chmod +x "$work/bin/"{mktemp,nix}
rc=0
PATH="$work/bin:$PATH" TEST_SCRATCH="$work/scratch" \
  bash "$fixture/run.sh" --lease-only > "$work/result" 2>&1 || rc=$?
if [[ $rc != 17 || -e $work/scratch ]] || ! grep -q '^SCRATCH CLEANUP PASS:' "$work/result"; then
  printf 'Expected the staging-stop exit 17 and complete scratch removal; got exit %s\n' "$rc" >&2
  while IFS= read -r line; do printf '%s\n' "$line"; done < "$work/result" >&2
  exit 1
fi
for entry in "$fixture/fixture" "$fixture/fixture/nested" "$fixture/fixture/nested/marker"; do
  [[ ! -w $entry ]] || { echo 'Frozen source became writable' >&2; exit 1; }
done
[[ $(<"$fixture/fixture/nested/marker") == 'fixture marker' ]]
echo 'PASS: launcher removed nested scratch copied from a read-only fixture and preserved the source'
