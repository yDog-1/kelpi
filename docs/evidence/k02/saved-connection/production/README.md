# Check saved SSH against the pinned app dependencies

Build the debug overlay from the app worktree whose `HEAD` you want to test. The build creates a temporary detached worktree at that commit. It copies the pinned `.herdr-maven` publication and runs the committed publisher's `--check` against the actual `HEAD`. Gradle also runs the app's Android AAR and Bouncy Castle checksum checks. The overlay adds instrumentation only to the temporary worktree. It uses the disposable application ID `jp.ydog.kelpi.k02` and disables backup. It does not change the input worktree or add any hooks to the ordinary app APK.

Use the [saved connection setup](../README.md#run) for the toolchain and private `k02saved` AVD. Prepare a separate `K02_WORK` for each Android version. Run one emulator at a time because the wrapper owns local ports 22568, 22570, and 22571. Use loopback and synthetic credentials only.

```sh
docs/evidence/k02/saved-connection/production/build.sh \
  /path/to/app-worktree /path/to/pinned/.herdr-maven "$K02_WORK/out"
docs/evidence/k02/saved-connection/emulator-shell.sh python3 \
  docs/evidence/k02/saved-connection/run.py --production \
  emulator-22570 "$K02_WORK/out/k02-commit-debug.apk"
```

Record the app commit, SDK receipt, APK SHA-256, Android API, and runner output together. `--development` before the build paths uses uncommitted app sources and app dependency files from the input worktree. Its APK is `k02-development-debug.apk`. Do not use it as evidence for an app commit.

See the [API 36 and API 26 baseline at `cc562e9`](baseline-cc562e9.md) for the historical result. That run used the probe at `606d15a`. Its live ciphertext check describes the old opener, not the current probe.

The current runner checks four boundaries:

1. Save a synthetic profile and force-stop the app. Reopen it with `SavedHostSsh` and list the fixture terminal. Rotate the fixture host key at the same endpoint. Require `HOST_KEY_CHANGED` and no new remote command.
2. Accept TCP on a disposable peer and check that the SSH stage is empty before sending pre-banner lines. Send only harmless text, never an SSH identification string. Instruct Android to cancel the still-running `SavedHostSsh.open` job. Require acknowledgment after the app joins the job, and require EOF or reset on the peer's read side within the host deadline. The peer does not close first. Instrumentation stays alive until the host sees the close and rechecks the stage, so process exit cannot make this check pass.
3. Independently leave the pre-banner peer open and silent after two harmless lines. Require the unmodified `SavedHostSsh` default deadline to expire with `OPEN_TIMEOUT`, join the job, and observe client EOF or reset while instrumentation remains alive. Check that the stage stays empty and no additional fixture command runs. No process stop or caller cancellation causes this close.
4. Open `EncryptedSshKey.withKeyFiles` with the stored synthetic credential. Keep its load callback blocked while the host checks that the live profile process owns the encrypted lease. Force-stop the profile process and require that the same encrypted file remains. Reopen against the rotated host in a new process. Require changed-key rejection and an empty stage. The probe seeds the orphan without starting an SSH handshake.

The runner scans the live staged file, final app data, and logcat for the synthetic private key in PEM and DER forms. These are point-in-time checks, not proof of memory erasure or backup behavior.

Run `python3 -B docs/evidence/k02/saved-connection/test-banner-peer.py` to check the peer locally without starting ADB or Android.
