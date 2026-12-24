#!/usr/bin/env bash
set -euo pipefail
script_dir=$(cd "$(dirname "$0")" && pwd -P)
case "$script_dir" in /tmp|/tmp/*) echo 'worktree must be outside /tmp' >&2; exit 1;; esac
command -v Xvfb >/dev/null
if [[ ${1:-} != --inside ]]; then
  scratch=$(mktemp -d /tmp/kelpi-l01-creation.XXXXXXXX)
  trap 'rm -rf "$scratch"; test ! -e "$scratch" && echo "scratch cleanup: verified"' EXIT
  parent_pid_ns=$(readlink /proc/self/ns/pid)
  parent_net_ns=$(readlink /proc/self/ns/net)
  parent_mnt_ns=$(readlink /proc/self/ns/mnt)
  env -i PATH="$PATH" LANG=C.UTF-8 unshare -Ur -m -n -p -f --kill-child --mount-proc \
    bash --noprofile --norc "$0" --inside "$scratch" "$parent_pid_ns" "$parent_net_ns" "$parent_mnt_ns"
  echo 'namespace processes: exited'
  exit
fi
umask 077
if [[ $# -ne 5 || $$ -ne 1 || $(readlink /proc/self/ns/pid) == "$3" || $(readlink /proc/self/ns/net) == "$4" || $(readlink /proc/self/ns/mnt) == "$5" ]]; then
  echo 'refusing inside mode without new PID, network, and mount namespaces' >&2; exit 1
fi
links=$(ip -o link show)
routes4=$(ip route show)
routes6=$(ip -6 route show)
if [[ $(printf '%s\n' "$links" | wc -l) -ne 1 || ! $links =~ ^[0-9]+:\ lo: || -n $routes4 || -n $routes6 ]]; then
  echo 'network isolation check failed' >&2; exit 1
fi
mount --bind "$2" /tmp
cd /tmp
echo 'boundary: private PID/mount/network namespaces; one interface; no IPv4/IPv6 routes'
export HOME=/tmp/home XDG_RUNTIME_DIR=/tmp/run HERDR_APP_HOME=/tmp/desktop
export XDG_CONFIG_HOME=/tmp/config XDG_STATE_HOME=/tmp/state XDG_CACHE_HOME=/tmp/cache XDG_DATA_HOME=/tmp/data TMPDIR=/tmp
export HC_SESSION=l01-creation HC_SOCKET=/tmp/run/l01.sock HERDR_APP_NO_UPDATE=1 HERDR_TELEMETRY=0 DO_NOT_TRACK=1 LIBGL_ALWAYS_SOFTWARE=1
mkdir "$HOME" "$XDG_RUNTIME_DIR" "$HERDR_APP_HOME" "$XDG_CONFIG_HOME" "$XDG_STATE_HOME" "$XDG_CACHE_HOME" "$XDG_DATA_HOME"
test ! -e "$HC_SOCKET" && test ! -e "$HERDR_APP_HOME/herdr-app.sock"
cleanup() {
  set +e
  herdr-app do app.quit >/dev/null 2>&1
  [[ -z ${desktop_pid:-} ]] || wait "$desktop_pid" 2>/dev/null
  hc server stop >/dev/null 2>&1
  test ! -e "$HC_SOCKET" && echo 'Core socket cleanup: verified' || echo 'Core socket cleanup: UNVERIFIED'
  if [[ -n ${xvfb_pid:-} ]]; then kill "$xvfb_pid" 2>/dev/null; wait "$xvfb_pid" 2>/dev/null; kill -0 "$xvfb_pid" 2>/dev/null || echo 'Xvfb cleanup: verified'; fi
}
trap cleanup EXIT
hc_version=$(hc --version); app_version=$(herdr-app --version)
printf '%s\n%s\n' "$hc_version" "$app_version"
[[ $hc_version == 'hc 0.1.23' && $app_version == 'herdr-app 0.1.21' ]] || { echo 'unsupported versions' >&2; exit 1; }
hc server start
test -S "$HC_SOCKET"
Xvfb -displayfd 3 -screen 0 1280x800x24 -nolisten tcp -ac 3>/tmp/display >/tmp/xvfb.log 2>&1 & xvfb_pid=$!
for i in {1..100}; do [[ -s /tmp/display ]] && break; sleep .1; done
test -s /tmp/display
export DISPLAY=:$(</tmp/display)
herdr-app >/tmp/desktop.log 2>&1 & desktop_pid=$!
for i in {1..150}; do herdr-app status >/dev/null 2>&1 && break; sleep .1; done
herdr-app status
python3 -B "$script_dir/creation.py"
herdr-app do app.quit
wait "$desktop_pid"
unset desktop_pid
if herdr-app status >/dev/null 2>&1; then echo 'desktop cleanup: FAILED'; exit 1; fi
echo 'first desktop process exited; status unavailable'
herdr-app >/tmp/desktop-reopen.log 2>&1 & desktop_pid=$!
for i in {1..150}; do herdr-app status >/dev/null 2>&1 && break; sleep .1; done
herdr-app status >/dev/null
python3 -B "$script_dir/creation.py" --verify-reopen
herdr-app do app.quit
wait "$desktop_pid"
unset desktop_pid
if herdr-app status >/dev/null 2>&1; then echo 'desktop cleanup: FAILED'; exit 1; fi
echo 'desktop processes and status cleanup: verified'
