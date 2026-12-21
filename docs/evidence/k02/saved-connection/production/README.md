# Check saved SSH against the pinned app dependencies

This recipe reproduces the saved SSH evidence from before the Maven Central migration. Use an app worktree at the commit named in the result you want to reproduce. The build creates a temporary detached worktree at that commit. It copies the pinned `.herdr-maven` publication and runs the committed publisher's `--check` against the actual `HEAD`. Gradle also runs the app's Android AAR and Bouncy Castle checksum checks. The overlay adds instrumentation only to the temporary worktree. It uses the disposable application ID `jp.ydog.kelpi.k02` and disables backup. It does not change the input worktree or add any hooks to the ordinary app APK.

## Prepare the production overlay

This guide uses the production build and runner. The [other saved connection guide](../README.md) builds an unpublished SDK and is not the production recipe.

Accept the Android SDK license. Use Linux x86_64 with JDK 17, Python 3, OpenSSH, `hc` 0.1.23, `flock`, `ip`, `ss`, `timeout`, and `unshare`. The host must permit unprivileged user, network, PID, and mount namespaces, including `--map-current-user` and `--mount-proc`. The emulator needs a working x86_64 acceleration or software-emulation setup. If these facilities are unavailable, use a host that provides them. Do not substitute the host network or a shared ADB server.

Set `JAVA_HOME` and `ANDROID_HOME` to your configured JDK and writable Android SDK. Put the SDK command-line tools in `cmdline-tools/latest`, or set `CMDLINE_TOOLS` to their installed directory. Install the packages before entering the network namespace. Resolve both image packages from the configured SDK repository rather than a personal AVD or image cache. Record the installed image revisions from `source.properties` with the evidence. The historical API 26 image revision was not recorded, so this procedure cannot recreate that exact image revision.

```sh
export JAVA_HOME=/path/to/jdk17 ANDROID_HOME=/path/to/writable/android-sdk
export CMDLINE_TOOLS="${CMDLINE_TOOLS:-$ANDROID_HOME/cmdline-tools/latest}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
"$CMDLINE_TOOLS/bin/sdkmanager" --sdk_root="$ANDROID_HOME" \
  'platform-tools' 'emulator' 'platforms;android-36' 'build-tools;36.0.0' \
  'system-images;android-26;google_apis;x86_64' \
  'system-images;android-36;google_apis;x86_64'
for api in 26 36; do
  grep -E '^(Pkg.Revision|Pkg.Path)[[:space:]]*=' \
    "$ANDROID_HOME/system-images/android-$api/google_apis/x86_64/source.properties"
done
export K02_ROOT=$(mktemp -d "${TMPDIR:-/tmp}/kelpi-k02-production.XXXXXXXX")
chmod 700 "$K02_ROOT"
mkdir -p "$K02_ROOT/out"
docs/evidence/k02/saved-connection/production/build.sh \
  /path/to/app-worktree /path/to/pinned/.herdr-maven "$K02_ROOT/out"
```

Use the trusted pinned publication described in the app worktree's `AGENTS.md`. If the downloaded AAPT2 cannot execute, set `AAPT2_OVERRIDE` to the SDK build-tools `aapt2`. Do not change the app's target API 36 to run the API 26 image.

## Create fresh AVDs

Create a separate private AVD and home for each API. The package path passed to `avdmanager` resolves in `ANDROID_HOME`. Stop if either creation fails.

```sh
for api in 26 36; do
  work="$K02_ROOT/api$api"
  mkdir -p "$work"/{avd,user,home,tmp}
  printf 'no\n' | HOME="$work/home" ANDROID_USER_HOME="$work/user" \
    ANDROID_AVD_HOME="$work/avd" "$CMDLINE_TOOLS/bin/avdmanager" \
    create avd -n k02saved -k "system-images;android-$api;google_apis;x86_64"
done
```

## Run in isolated namespaces

Run from the repository root. Use synthetic credentials only. Set `K02_LOCK_DIR` to an existing directory owned by your user with mode 700. Its path and parent directories must be trusted and private from other users. All cooperating runs on this host must use the same directory and lock file. The exclusive `flock` leases ports 22568, 22570, and 22571 among those runs until the wrapper and teardown finish. The lock does not prevent unrelated processes from binding the ports. The following creates one network namespace per API and runs the production runner inside it. It checks that loopback is the only interface, no routes or TCP listeners exist initially, and the namespace differs from the host. The wrapper starts its private ADB server and emulator as children. Before any ADB client, it checks that their captured PIDs own loopback ports 22568, 22570, and 22571. The wrapper uses `--one-device kelpi-k02-no-usb`, `-ports 22570,22571`, `-read-only`, `-no-snapshot`, `-no-window`, `-no-audio`, `-no-boot-anim`, `-gpu swiftshader_indirect`, and `-no-metrics`. These are the nondefault options used by the recorded observer run.

```sh
(
set -euo pipefail
: "${K02_LOCK_DIR:?Set K02_LOCK_DIR to a trusted private directory}"
[[ ! -L $K02_LOCK_DIR && -d $K02_LOCK_DIR ]]
lock_dir_info=$(stat -c '%u %a' -- "$K02_LOCK_DIR")
[[ $lock_dir_info == "$(id -u) 700" ]]
[[ ! -L $K02_LOCK_DIR/kelpi-k02-22568-22570.lock ]]
umask 077
exec 9>"$K02_LOCK_DIR/kelpi-k02-22568-22570.lock"
flock -n -x 9
OUTSIDE_NET=$(readlink /proc/self/ns/net)
export REPO_ROOT="$PWD" OUTSIDE_NET
listeners=$(timeout 10 ss -H -ltnp '( sport = :22568 or sport = :22570 or sport = :22571 )')
[[ -z $listeners ]]
for api in 26 36; do
  export API="$api" K02_WORK="$K02_ROOT/api$api"
  timeout -k 15 650 unshare --user --map-current-user --keep-caps --net \
    --fork --pid --mount-proc --kill-child=TERM bash -euo pipefail -c '
    export ANDROID_SDK_ROOT="$ANDROID_HOME" TMPDIR="$K02_WORK/tmp"
    unset ADB_SERVER_SOCKET ANDROID_ADB_SERVER_PORT ANDROID_SERIAL ADB_VENDOR_KEYS ANDROID_EMULATOR_HOME
    inside_net=$(readlink /proc/self/ns/net)
    [[ $inside_net != "$OUTSIDE_NET" ]]
    ip link set lo up
    ip -j link show | python3 -c '\''import json,sys; x=json.load(sys.stdin); assert [i["ifname"] for i in x]==["lo"] and "UP" in x[0]["flags"]'\''
    routes4=$(ip -4 route show)
    routes6=$(ip -6 route show)
    [[ -z $routes4 && -z $routes6 ]]
    listeners=$(timeout 10 ss -H -ltnp); [[ -z $listeners ]]
    status=0
    "$REPO_ROOT/docs/evidence/k02/saved-connection/emulator-shell.sh" bash -euo pipefail -c '\''
      adb=("$ANDROID_HOME/platform-tools/adb" -H 127.0.0.1 -P 22568)
      device=("${adb[@]}" -s emulator-22570)
      check_clean() {
        local status=$? reverse= packages= inspected=0
        trap - EXIT
        if [[ $preflight_ok == 1 ]]; then
          inspected=1
          reverse=$(timeout 10 "${device[@]}" reverse --list) || inspected=0
          packages=$(timeout 10 "${device[@]}" shell pm list packages jp.ydog.kelpi) || inspected=0
        fi
        if [[ $inspected == 1 && ! $reverse =~ [^[:space:]] && ! $packages =~ [^[:space:]] ]]; then
          echo DEVICE_PACKAGE_AND_REVERSE_CLEANUP_PASS
        else
          echo DEVICE_PACKAGE_AND_REVERSE_CLEANUP_NOT_PROVEN >&2
          [[ $status != 0 ]] || status=95
        fi
        exit "$status"
      }
      preflight_ok=0
      trap check_clean EXIT
      ready=0
      for ((i=0; i<35; i++)); do
        if devices=$(timeout 5 "${adb[@]}" devices) &&
           [[ $(printf "%s\n" "$devices" | awk "NR>1 && NF {print \$1,\$2}") == "emulator-22570 device" ]] &&
           props=$(timeout 10 "${device[@]}" shell getprop ro.build.version.sdk | tr -d "\r") &&
           [[ $props == "$API" ]] &&
           pm=$(timeout 10 "${device[@]}" shell pm path android) && [[ $pm == package:* ]]; then
          ready=$((ready+1)); [[ $ready != 8 ]] || break
        else ready=0; fi
        sleep 1
      done
      [[ $ready == 8 ]]
      avd_name=$(timeout 10 "${device[@]}" emu avd name | tr -d "\r" | head -1)
      [[ $avd_name == k02saved ]]
      reverse=$(timeout 10 "${device[@]}" reverse --list)
      packages=$(timeout 10 "${device[@]}" shell pm list packages jp.ydog.kelpi)
      [[ ! $reverse =~ [^[:space:]] && ! $packages =~ [^[:space:]] ]]
      listeners=$(timeout 10 ss -H -ltnp "( sport = :5037 )"); [[ -z $listeners ]]
      preflight_ok=1
      python3 -B "$REPO_ROOT/docs/evidence/k02/saved-connection/run.py" --production \
        emulator-22570 "$K02_ROOT/out/k02-commit-debug.apk"
    '\'' || status=$?
    listeners=$(timeout 10 ss -H -ltnp) || exit 96
    [[ -z $listeners ]] || { echo NAMESPACE_LISTENERS_NOT_CLEAN >&2; exit 96; }
    fixture=$(find "$TMPDIR" -maxdepth 1 -mindepth 1 -name "kelpi-a02-*" -print -quit) || exit 96
    [[ -z $fixture ]] || exit 96
    echo NAMESPACE_TCP_AND_FIXTURE_DIRECTORY_CLEANUP_PASS
    exit "$status"
  ' > "$K02_WORK/result.log" 2>&1
  listeners=$(timeout 10 ss -H -ltnp '( sport = :22568 or sport = :22570 or sport = :22571 )')
  [[ -z $listeners ]]
done
)
```

Inspect both result logs and exit statuses. The runner removes its own reverse mappings, probe package, and fixture. The wrapper sends TERM, then KILL if needed, to its captured emulator and ADB child PIDs and waits for them. The final checks run inside the namespace before it exits. A failed or interrupted run without both cleanup messages does not prove cleanup. Inspect the owned processes and scratch directory before removing it. Do not kill a server selected by port or touch another user's AVD. After both runs, remove only `K02_ROOT` when no owned process still uses it.

Record the app commit, SDK receipt, APK SHA-256, Android API, and runner output together. `--development` before the build paths uses uncommitted app sources and app dependency files from the input worktree. Its APK is `k02-development-debug.apk`. Do not use it as evidence for an app commit.

See the [API 36 and API 26 baseline at `cc562e9`](baseline-cc562e9.md) for the historical result. That run used the probe at `606d15a`. Its live ciphertext check describes the old opener, not the current probe.

The current runner checks four boundaries:

1. Save a synthetic profile and force-stop the app. Reopen it with `SavedHostSsh` and list the fixture terminal. Rotate the fixture host key at the same endpoint. Require `HOST_KEY_CHANGED` and no new remote command.
2. Accept TCP on a disposable peer and check that the SSH stage is empty before sending pre-banner lines. Send only harmless text, never an SSH identification string. Instruct Android to cancel the still-running `SavedHostSsh.open` job. Require acknowledgment after the app joins the job, and require EOF or reset on the peer's read side within the host deadline. The peer does not close first. Instrumentation stays alive until the host sees the close and rechecks the stage, so process exit cannot make this check pass.
3. Independently leave the pre-banner peer open and silent after two harmless lines. Require the unmodified `SavedHostSsh` default deadline to expire with `OPEN_TIMEOUT`, join the job, and observe client EOF or reset while instrumentation remains alive. Check that the stage stays empty and no additional fixture command runs. No process stop or caller cancellation causes this close.
4. Open `EncryptedSshKey.withKeyFiles` with the stored synthetic credential. Keep its load callback blocked while the host checks that the live profile process owns the encrypted lease. Force-stop the profile process and require that the same encrypted file remains. Reopen against the rotated host in a new process. Require changed-key rejection and an empty stage. The probe seeds the orphan without starting an SSH handshake.

The runner scans the live staged file, final app data, and logcat for the synthetic private key in PEM and DER forms. These are point-in-time checks, not proof of memory erasure or backup behavior.

Run `python3 -B docs/evidence/k02/saved-connection/test-banner-peer.py` to check the peer locally without starting ADB or Android.
