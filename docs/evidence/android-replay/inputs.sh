#!/usr/bin/env bash

load_replay_inputs() {
  local store=/nix/store
  : "${W01_NIXPKGS:=$store/k4kd569zprh4iiyhjdj9dr75q4c76nia-agx186f1zsr1bwdq57bf1mcz1x4nr7x7-source}"
  : "${W01_CORE:=$store/2k6wivdphwnlliai1df0csgx96syiljw-herdr-core-0.1.23}"
  : "${W01_HERDR:=$store/2mjqsa7ksv1y9gl8xx4x3qqn1wyn19yn-herdr-desktop-0.1.21}"
  : "${W01_PI:=$store/h27rjbijzailqyynvnrjq0jq9zpan72z-pi-1.10.0}"
  : "${W01_PYTHON:=$store/9qkpw9669q6w9nl6bmh2k35nq76i52nf-python3-3.13.18}"
  : "${W01_XVFB:=$store/l6m31fblckwsq4nbqpcwq23zhw8alga2-xvfb-21.1.25}"
  : "${W01_MESA:=$store/x1yrdhwasbwp1m6f02m4s6hy3nj4znkl-mesa-26.3.2}"
  : "${W01_SDK:=$store/3x7d9bx21ir9pm8hq7m4w0x1fiz4k4sv-androidsdk/libexec/android-sdk}"
  : "${W01_EMULATOR:=$store/7dmnnlj1wsc78fwmirdr7vzr2l4hrxwy-android-sdk-emulator-37.3.9/libexec/android-sdk/emulator/emulator}"
  : "${W01_IMAGE:=$W01_SDK/system-images/android-36/default/x86_64}"
  local input
  for input in "$W01_NIXPKGS" "$W01_CORE" "$W01_HERDR" "$W01_PI" "$W01_PYTHON" "$W01_XVFB" "$W01_MESA" "$W01_SDK" "$W01_EMULATOR" "$W01_IMAGE"; do
    if [[ $input != "$store/"* || ! -e $input ]]; then
      printf 'Missing or invalid local Nix store input: %s\n' "$input" >&2
      return 2
    fi
  done
  export W01_NIXPKGS W01_CORE W01_HERDR W01_PI W01_PYTHON W01_XVFB W01_MESA W01_SDK W01_EMULATOR W01_IMAGE
}
