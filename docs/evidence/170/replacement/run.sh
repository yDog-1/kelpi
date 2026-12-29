#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
ulimit -c 0
usage() { echo 'Usage: bash run.sh [--metadata | --terminal-removal | --history-activity | --activity | --status | --status-diagnostics {fault|no-fault} | --get-once {baseline|fixed}] CANDIDATE.apk EXPECTED_SHA256 SOURCE_COMMIT | --lease-only' >&2; exit 2; }
[[ $EUID != 0 ]] || usage
src=$(dirname "$(readlink -f "$0")")
repo=$(realpath "$src/../../../..")
mode=product
fault=fault
witness=
get_once=
activity=
history_activity=
case ${1-} in
  --metadata) mode=metadata; shift ;;
  --terminal-removal) mode=removal; shift ;;
  --history-activity) mode=status; history_activity=1; witness=1; shift ;;
  --activity) mode=status; activity=1; witness=1; shift ;;
  --status) mode=status; shift ;;
  --status-diagnostics)
    [[ ${2-} == fault || ${2-} == no-fault ]] || usage
    mode=status
    fault=$2
    witness=1
    shift 2
    ;;
  --get-once)
    [[ ${2-} == baseline || ${2-} == fixed ]] || usage
    mode=status
    get_once=$2
    witness=1
    shift 2
    ;;
esac
if [[ $mode == product && $# == 1 && $1 == --lease-only ]]; then
  mode=lease-only
else
  [[ $# == 3 && $2 =~ ^[a-f0-9]{64}$ && $3 =~ ^[a-f0-9]{40}$ && -f $1 ]] || usage
  apk=$(realpath "$1")
  expected=$2
  revision=$3
fi
source "$repo/docs/evidence/android-replay/inputs.sh"
load_replay_inputs
sdk=$W01_SDK
emulator=$W01_EMULATOR
image=$W01_IMAGE
scratch=$(mktemp -d /tmp/kelpi192-run.XXXXXXXX)
printf 'Owned runtime directory: %s\n' "$scratch"
if [[ $witness ]]; then
  private_logs=$(mktemp -d /tmp/kelpi170-diagnostics.XXXXXXXX)
  printf 'Private diagnostics (%s): %s\n' "${get_once:+get-once-}${get_once:-$fault}" "$private_logs"
fi
cleanup() {
  local rc=$?
  if [[ $witness && -d $scratch/diagnostics ]]; then
    cp -- "$scratch"/diagnostics/* "$private_logs/" || rc=1
  fi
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
cp "$repo/docs/evidence/android-replay/lease.sh" .
cp "$repo/docs/evidence/w01/stale-send/vm-quit.py" .
cp -r "$src/fixture" .
find ./fixture -type d ! -perm -u+w -exec chmod u+w -- {} +
if [[ $mode == removal ]]; then
  cp "$repo/docs/evidence/163/removal_ui.py" .
fi
if [[ $mode == status ]]; then
  cp "$src"/{status_ui.py,status_witness.py} .
  cp "$repo/docs/evidence/s04-view/fixture.py" fixture/s04.py
  cp "$repo/docs/evidence/w01/stale-send/model.py" fixture/status_model.py
fi
if [[ $mode == status || $mode == removal ]]; then
  git -C "$repo" show "$revision:host/pi/kelpi-bridge.ts" > bridge.ts
else
  cp "$repo/host/pi/kelpi-bridge.ts" bridge.ts
fi
if [[ $mode != lease-only ]]; then
  cp -- "$apk" app-debug.apk
  printf '%s  app-debug.apk\n' "$expected" | sha256sum --check
  if [[ $get_once == fixed ]]; then
    printf 'Caller-supplied APK source or patch base: %s\nFixture bridge source commit: %s\n' "$revision" "$revision"
  else
    printf 'Caller-supplied APK source commit: %s\n' "$revision"
  fi
  printf 'APK SHA-256: %s\n' "$expected"
  printf 'Fixture bridge SHA-256: '
  sha256sum bridge.ts
  python3 -IB "$repo/docs/evidence/r01/check-apk.py" app-debug.apk --release --aapt2 "$sdk/build-tools/36.0.0/aapt2"
fi
ssh-keygen -q -t ed25519 -N '' -C w01-disposable-provision -f client
timeout -k 10 240 nix build --offline --timeout 120 --builders '' --option substitute false -f guest.nix \
  --arg nixpkgs "$W01_NIXPKGS" \
  --argstr core "$W01_CORE" \
  --argstr herdr "$W01_HERDR" \
  --argstr pi "$W01_PI" \
  --argstr python "$W01_PYTHON" \
  --argstr xvfb "$W01_XVFB" \
  --argstr mesa "$W01_MESA" \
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
  MODE="$mode" LIVE_HISTORY="$history_activity" LIVE_ACTIVITY="$activity" STATUS_FAULT="$fault" STATUS_WITNESS="$witness" GET_ONCE="$get_once" SDK="$sdk" EMULATOR="$emulator" ADB="$sdk/platform-tools/adb" IMAGE="$image" \
  unshare -Urmnpf --propagation private --kill-child --mount-proc bash "$PWD/inner.sh" inner
