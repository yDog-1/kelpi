#!/usr/bin/env bash
set -Eeuo pipefail
trap 'echo "Private Android setup failed at line $LINENO" >&2' ERR

: "${ANDROID_HOME:?Set ANDROID_HOME to an installed Android SDK}"
SDK=$(realpath "$ANDROID_HOME")
[[ -x $SDK/platform-tools/adb && -x $SDK/emulator/emulator && -d $SDK/system-images/android-36/google_apis/x86_64 ]] || {
  echo 'ANDROID_HOME must contain adb, emulator, and the API 36 google_apis x86_64 image' >&2
  exit 1
}
if (( $# == 0 )); then
  echo "Usage: $0 command [argument ...]" >&2
  exit 2
fi

# Only the repository and Nix store are visible from the host, both read-only.
if [[ ${1:-} != --inside-isolated-android ]]; then
  script=$(realpath "$0")
  repo=$(git -C "$(dirname "$script")" rev-parse --show-toplevel)
  bwrap=${BWRAP:-bwrap}
  command -v "$bwrap" >/dev/null || { echo 'Install bubblewrap or set BWRAP to its executable' >&2; exit 1; }
  shell=$(realpath "$(command -v bash)")
  envbin=$(realpath "$(command -v env)")
  path=
  IFS=: read -ra entries <<< "$PATH"
  for entry in "${entries[@]}"; do
    [[ -d $entry ]] || continue
    resolved=$(realpath "$entry")
    [[ $resolved == /nix/store/* ]] && path=${path:+$path:}$resolved
  done
  exec "$bwrap" --die-with-parent --unshare-all --uid 0 --gid 0 --cap-add CAP_NET_ADMIN \
    --ro-bind /nix/store /nix/store --ro-bind "$repo" "$repo" \
    --proc /proc --dev /dev --dev-bind /dev/kvm /dev/kvm \
    --tmpfs /tmp --tmpfs /kelpi-home --dir /bin --dir /usr/bin \
    --symlink "$shell" /bin/sh --symlink "$envbin" /usr/bin/env \
    --setenv PATH "$path" --setenv HOME /kelpi-home --chdir "$repo" \
    "$shell" "$script" --inside-isolated-android "$@"
fi
shift
ip link set lo up
[[ $(ip -o link show | wc -l) == 1 && -z $(ip -4 route show) && -z $(ip -6 route show) ]]

unset ANDROID_EMULATOR_HOME ANDROID_SDK_HOME ANDROID_PREFS_ROOT ANDROID_PRODUCT_OUT ANDROID_BUILD_TOP ADB_VENDOR_KEYS
export HOME=/kelpi-home TMPDIR=/tmp ANDROID_USER_HOME=/kelpi-home/.android ANDROID_AVD_HOME=/kelpi-home/avd
export KELPI_176_AVD=kelpi176
export ANDROID_HOME=$SDK ANDROID_SDK_ROOT=$SDK ADB_SERVER_SOCKET=tcp:127.0.0.1:20738 ANDROID_ADB_SERVER_PORT=20738
export ADB_USB=0 ADB_MDNS_AUTO_CONNECT=0 ADB_LOCAL_TRANSPORT_MAX_PORT=5691
export PATH="$SDK/platform-tools:$SDK/emulator:$PATH"
export ANDROID_SERIAL=emulator-5690
mkdir -p "$ANDROID_USER_HOME" "$ANDROID_AVD_HOME/kelpi176.avd"
printf 'avd.ini.encoding=UTF-8\npath=%s/kelpi176.avd\ntarget=android-36\n' "$ANDROID_AVD_HOME" > "$ANDROID_AVD_HOME/kelpi176.ini"
printf 'AvdId=kelpi176\navd.ini.displayname=kelpi176\nimage.sysdir.1=%s/system-images/android-36/google_apis/x86_64/\nhw.cpu.arch=x86_64\nhw.ramSize=2048\nhw.lcd.width=1080\nhw.lcd.height=1920\nhw.lcd.density=420\nhw.gpu.enabled=yes\nhw.gpu.mode=swiftshader_indirect\ndisk.dataPartition.size=3G\n' "$SDK" > "$ANDROID_AVD_HOME/kelpi176.avd/config.ini"
adb_server=("$SDK/platform-tools/adb" -H 127.0.0.1 -P 20738)
adb_device=("${adb_server[@]}" -s "$ANDROID_SERIAL")
adbpid= emupid=
cleanup() {
  local status=$?
  trap - EXIT
  if [[ -n $emupid ]]; then kill "$emupid" 2>/dev/null || :; wait "$emupid" 2>/dev/null || :; fi
  if [[ -n $adbpid ]]; then kill "$adbpid" 2>/dev/null || :; wait "$adbpid" 2>/dev/null || :; fi
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
[[ -z $(ss -Hltn 'sport = :20738') ]]
"$SDK/platform-tools/adb" -L tcp:20738 nodaemon server >/tmp/adb.log 2>&1 &
adbpid=$!
for ((i=0; i<40; i++)); do
  if ! kill -0 "$adbpid" 2>/dev/null; then echo 'ADB server exited:' >&2; tail -30 /tmp/adb.log >&2; exit 1; fi
  listeners=$(ss -Hltnp 'sport = :20738')
  [[ $listeners != *$'\n'* && $listeners == *"pid=$adbpid,"* && $listeners == *'127.0.0.1:20738'* ]] && break
  sleep .25
done
[[ $listeners != *$'\n'* && $listeners == *"pid=$adbpid,"* && $listeners == *'127.0.0.1:20738'* ]]
transports() { timeout 5 "${adb_server[@]}" devices | awk 'NR>1 && NF {print $1, $2}'; }
[[ -z $(transports) ]]
"$SDK/emulator/emulator" -avd "$KELPI_176_AVD" -port 5690 -wipe-data -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -no-metrics >/tmp/emulator.log 2>&1 &
emupid=$!
boot=
for ((i=0; i<180; i++)); do
  if ! kill -0 "$emupid" 2>/dev/null; then echo 'Emulator exited during startup:' >&2; tail -30 /tmp/emulator.log >&2; exit 1; fi
  devices=$(transports)
  case "$devices" in
    ''|'emulator-5690 offline') ;;
    'emulator-5690 device') boot=$(timeout 5 "${adb_device[@]}" shell getprop sys.boot_completed | tr -d '\r'); [[ $boot != 1 ]] || break ;;
    *) echo "Unexpected adb transports: $devices" >&2; exit 1 ;;
  esac
  sleep 1
done
[[ $boot == 1 ]]
prop() { timeout 5 "${adb_device[@]}" shell getprop "$1" | tr -d '\r'; }
[[ $(prop ro.kernel.qemu) == 1 && $(prop ro.build.version.sdk) == 36 ]]
[[ $(timeout 5 "${adb_device[@]}" emu avd name | tr -d '\r') == "$KELPI_176_AVD"$'\nOK' ]]
unlocked=false
for ((i=0; i<30; i++)); do
  timeout 5 "${adb_device[@]}" shell input keyevent 82
  policy=$(timeout 5 "${adb_device[@]}" shell dumpsys window policy | tr -d '\r')
  state=$(timeout 5 "${adb_device[@]}" shell am get-started-user-state 0 | tr -d '\r')
  if [[ $policy == *'mIsShowing=false'* && $policy == *'mInputRestricted=false'* && $state == RUNNING_UNLOCKED ]]; then
    unlocked=true
    break
  fi
  sleep 1
done
[[ $unlocked == true ]]
packages=$(timeout 10 "${adb_device[@]}" shell pm list packages | tr -d '\r')
if grep -Eq '^package:jp\.ydog\.kelpi($|\.)' <<< "$packages"; then echo 'Kelpi package already installed; refusing fixture' >&2; exit 1; fi
[[ $(transports) == 'emulator-5690 device' ]]
echo "Private Android ready: emulator-5690 API 36 $(prop ro.build.id), unlocked, no Kelpi package" >&2
trap - ERR
"$@"
