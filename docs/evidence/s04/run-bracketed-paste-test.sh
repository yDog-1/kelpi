#!/usr/bin/env bash
set -euo pipefail
if [[ $# != 1 ]]; then
    echo "Usage: bash $0 /path/to/termlib-git-repository" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
git clone -q --no-local --no-checkout "$1" "$tmp/source"
git -C "$tmp/source" -c advice.detachedHead=false checkout -q e3f4bdc3b3b5563fee54b0eca4b50d0e611bfd07
git -C "$tmp/source" apply "$here/connectbot-origin-close.patch"
git -C "$tmp/source" apply "$here/../../../gradle/patches/connectbot-bracketed-paste.patch"
git -C "$tmp/source" apply "$here/../../../gradle/patches/connectbot-ime-view.patch"
lib="$tmp/source/lib/src/main/cpp/libvterm"
cc -std=c99 -I"$lib/include" "$here/bracketed-paste-test.c" "$lib"/src/*.c -o "$tmp/test"
"$tmp/test"
echo 'Bracketed paste native state test passed.'
