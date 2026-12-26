#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
ulimit -c 0
usage() { echo 'Usage: bash run.sh CANDIDATE.apk EXPECTED_SHA256 SOURCE_COMMIT | --lease-only' >&2; exit 2; }
[[ $EUID != 0 ]] || usage
src=$(dirname "$(readlink -f "$0")")
repo=$(realpath "$src/../../../..")
mode=product
if [[ $# == 1 && $1 == --lease-only ]]; then
  mode=lease-only
else
  [[ $# == 3 && $2 =~ ^[a-f0-9]{64}$ && $3 =~ ^[a-f0-9]{40}$ && -f $1 ]] || usage
  apk=$(realpath "$1")
  expected=$2
  revision=$3
fi
store=/nix/store
sdk=$store/3x7d9bx21ir9pm8hq7m4w0x1fiz4k4sv-androidsdk/libexec/android-sdk
emulator=$store/7dmnnlj1wsc78fwmirdr7vzr2l4hrxwy-android-sdk-emulator-37.3.9/libexec/android-sdk/emulator/emulator
image=$sdk/system-images/android-36/default/x86_64
scratch=$(mktemp -d /tmp/kelpi192-run.XXXXXXXX)
printf 'Owned runtime directory: %s\n' "$scratch"
cleanup() {
  local rc=$?
  if rm -rf -- "$scratch" && [[ ! -e $scratch ]]; then
    echo 'SCRATCH CLEANUP PASS: removed owned runtime and credentials'
  else
    echo 'SCRATCH CLEANUP FAIL' >&2
    rc=1
  fi
  exit "$rc"
}
trap cleanup EXIT
trap 'exit 124' TERM INT
cd "$scratch"
export TMPDIR="$scratch"
cp "$src"/{guest.nix,inner.sh,setup_ui.py,drive.py} .
cp "$repo/docs/evidence/w01/stale-send/vm-quit.py" .
cp "$repo/host/pi/kelpi-bridge.ts" bridge.ts
cp -r "$src/fixture" .
if [[ $mode == product ]]; then
  cp -- "$apk" app-debug.apk
  printf '%s  app-debug.apk\n' "$expected" | sha256sum --check
  printf 'Caller-supplied APK source commit: %s\nAPK SHA-256: %s\n' "$revision" "$expected"
  printf 'Fixture bridge SHA-256: '
  sha256sum bridge.ts
  python3 -IB "$repo/docs/evidence/r01/check-apk.py" app-debug.apk --release --aapt2 "$sdk/build-tools/36.0.0/aapt2"
fi
ssh-keygen -q -t ed25519 -N '' -C w01-disposable-provision -f client
timeout -k 10 240 nix build --offline --timeout 120 --builders '' --option substitute false -f guest.nix \
  --arg nixpkgs "$store/k4kd569zprh4iiyhjdj9dr75q4c76nia-agx186f1zsr1bwdq57bf1mcz1x4nr7x7-source" \
  --argstr core "$store/2k6wivdphwnlliai1df0csgx96syiljw-herdr-core-0.1.23" \
  --argstr herdr "$store/2mjqsa7ksv1y9gl8xx4x3qqn1wyn19yn-herdr-desktop-0.1.21" \
  --argstr pi "$store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0" \
  --argstr python "$store/9qkpw9669q6w9nl6bmh2k35nq76i52nf-python3-3.13.18" \
  --argstr xvfb "$store/l6m31fblckwsq4nbqpcwq23zhw8alga2-xvfb-21.1.25" \
  --argstr mesa "$store/x1yrdhwasbwp1m6f02m4s6hy3nj4znkl-mesa-26.3.2" \
  --argstr fixture "$PWD/fixture" --argstr bridge "$PWD/bridge.ts" \
  --argstr clientKey "$PWD/client.pub" -o vm
for ns in user net pid mnt; do
  printf -v "parent_$ns" '%s' "$(readlink "/proc/self/ns/$ns")"
  export "parent_$ns"
done
parent_proc=$(stat -Lc '%d:%i' /proc)
parent_tmp=$(stat -Lc '%d:%i' /tmp)
timeout -k 20 750 env -i PATH="$PATH" HOME="$PWD" parent_user="$parent_user" parent_net="$parent_net" \
  parent_pid="$parent_pid" parent_mnt="$parent_mnt" parent_proc="$parent_proc" parent_tmp="$parent_tmp" \
  MODE="$mode" SDK="$sdk" EMULATOR="$emulator" ADB="$sdk/platform-tools/adb" IMAGE="$image" \
  unshare -Urmnpf --propagation private --kill-child --mount-proc bash "$PWD/inner.sh" inner
