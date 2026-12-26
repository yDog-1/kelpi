#!/usr/bin/env bash
set -euo pipefail

if [[ ${1:-} != sandbox ]]; then
  test_dir=$(mktemp -d)
  trap 'rm -rf -- "$test_dir"' EXIT
  timeout -k 3 15 unshare -Urmnpf --kill-child --mount-proc bash "$0" sandbox "$test_dir"
  exit
fi

src=$(dirname "$(readlink -f "$0")")
replays=("$src/replay.sh" "$src/../stale-send/replay.sh" "$src/../../170/replacement/inner.sh")
export MUTATION_LOG=$2/mutations
cat > "$2/watch.bash" <<'BASH'
mutation() { printf '%s\n' "$1" >> "$MUTATION_LOG"; exit 97; }
ip() { mutation ip; }
mount() { mutation mount; }
kill() { mutation kill; }
ss() { mutation ss; }
mkdir() { mutation mkdir; }
rm() { mutation rm; }
BASH

# Read-only control: each command must refuse before installing a cleanup trap or probing ADB.
watch=$2/watch.bash
check() {
  local reason=$1 status=0 output
  shift
  output=$("$@" env BASH_ENV="$watch" bash "$replay" inner 2>&1) || status=$?
  if [[ $status != 2 || $output != "Refused inner entry: $reason" || -e $MUTATION_LOG ]]; then
    printf 'Unexpected result (%s): %s\n' "$status" "$output" >&2
    exit 1
  fi
  printf 'PASS: %s; no mutation attempted\n' "$reason"
}
for replay in "${replays[@]}"; do
  printf '%s\n' "$replay"
  check 'requires unprivileged namespace launcher and PID 1'
  check '/proc does not present this shell as PID 1' unshare -Urmnpf --kill-child
  check 'missing caller user namespace ID' unshare -Urmnpf --kill-child --mount-proc
done
