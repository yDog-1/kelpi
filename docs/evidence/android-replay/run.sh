#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
ulimit -c 0

usage() {
  printf 'Usage: bash run.sh {w01|inbox|inbox-metadata} APK SHA256 SOURCE_COMMIT ARTIFACT_URL HERDR_KT_VERSION\n'
}
if [[ $# == 1 && $1 == --help ]]; then
  usage
  exit 0
fi
if [[ $# != 6 || $EUID == 0 || ! $1 =~ ^(w01|inbox|inbox-metadata)$ || ! -f $2 || ! $3 =~ ^[0-9a-f]{64}$ ||
      ! $4 =~ ^[0-9a-f]{40}$ || ! $5 =~ ^https://[^[:space:]]+$ || ! $6 =~ ^[0-9][a-zA-Z0-9.+-]*$ ]]; then
  usage >&2
  exit 2
fi
scenario=$1
apk=$(realpath -- "$2")
expected=$3
revision=$4
artifact=$5
sdk_version=$6
src=$(dirname "$(realpath -- "$0")")
source "$src/inputs.sh"
lease_log=$(mktemp -d /tmp/kelpi-replay.XXXXXXXX)
log=$lease_log/replay.log
printf 'Private replay log: %s\n' "$log"
printf 'Scenario: %s\nAPK source commit: %s\nAPK artifact: %s\nExpected APK SHA-256: %s\nDeclared herdr-kt version: %s\n' \
  "$scenario" "$revision" "$artifact" "$expected" "$sdk_version" > "$log"

run() {
  local actual
  actual=$(sha256sum < "$apk") || return
  printf 'Actual APK SHA-256: %s\n' "${actual%% *}"
  if [[ ${actual%% *} != "$expected" ]]; then
    echo 'APK SHA-256 mismatch' >&2
    return 2
  fi
  load_replay_inputs || return
  case $scenario in
    w01)
      python3 -IB "$src/../r01/check-apk.py" "$apk" --release --aapt2 "$W01_SDK/build-tools/36.0.0/aapt2" || return
      ANDROID_HOME="$W01_SDK" W01_APK_SHA256="$expected" \
        bash "$src/../w01/stale-send/replay.sh" "$apk" subscription
      ;;
    inbox)
      bash "$src/../170/replacement/run.sh" "$apk" "$expected" "$revision"
      ;;
    inbox-metadata)
      bash "$src/../170/replacement/run.sh" --metadata "$apk" "$expected" "$revision"
      ;;
  esac
}

status=0
run >> "$log" 2>&1 || status=$?
if (( status == 0 )); then
  if ! grep -q '^PRODUCT PASS:' "$log" || ! grep -q '^NAMESPACE CLEANUP PASS:' "$log" ||
     ! grep -q '^SCRATCH CLEANUP PASS:' "$log"; then
    echo 'Missing product or cleanup result' >> "$log"
    status=1
  fi
fi
printf 'Replay exit status: %s\n' "$status" | tee -a "$log"
grep -E '^(Android |Core |PRODUCT |NAMESPACE CLEANUP |SCRATCH CLEANUP )' "$log" || :
exit "$status"
