# Issue #123: completed Pi reply after SSH reconnect

**Draft replay. The baseline run stopped during Android setup.** No run has reached the TCP cut or reply recovery. Before using this check as regression evidence, verify that the baseline fails at reply recovery and that the fixed APK passes. `replay.sh` and `guest.nix` derive from the W01 harness. Consolidate the shared setup before merging.

The replay uses the ordinary launcher, a fresh emulator, a disposable NixOS SSH/Core host, one real Pi with the production bridge, and a gated local model. Both variants send one unique prompt, background Kelpi, release the model, and independently wait for Pi to finish. Both cut and restore the owned TCP proxy, check automatic reconnection while Kelpi is hidden, and check the same Pi and visible reply without resending.

- **Settled control** (default): Bring Kelpi back to the foreground before the cut. Require the selected terminal, the full unique reply, and **Response finished** in the same UI snapshot. Background Kelpi again, then cut and restore TCP. Require the same finished reply after reconnection. Use this mode on the baseline and fixed APKs to test completed reply recovery.
- **Fully hidden** (`KELPI_REPLAY_MODE=hidden`): Leave Kelpi hidden from model release through reconnection. The guest journal proves Pi finished, but not that Android received the settlement before the cut. This variant can exercise interrupted-turn recovery and is not a substitute for the settled control.

The guest observer compares the Core address, PID, process start ticks, and Pi session ID. It counts matching bridge prompt and assistant journal records, plus model invocations. These counts show no duplicate accepted execution in those sources. JVM bridge prompt-count assertions cover the client request boundary separately.

## Work-in-progress command

Review the [isolation guide](../test-isolation.md) and [W01 prerequisites](../w01/android-core/README.md), including the Android SDK terms. Supply locally realized inputs; do not use a shared emulator, host, or credentials. The image path is the directory containing `system.img`, not its enclosing Nix package. The APK digest must be recorded independently.

```sh
# From the repository root, set these to locally realized inputs.
export W01_NIXPKGS=/nix/store/REPLACE-nixpkgs-source
export W01_CORE=/nix/store/REPLACE-herdr-core-0.1.23
export W01_PI=/nix/store/REPLACE-pi-1.10.0
export W01_PYTHON=/nix/store/REPLACE-python3
export ANDROID_HOME=/path/to/android-sdk
export W01_EMULATOR=/path/to/emulator
export W01_IMAGE=/path/to/system-images/android-36/default/x86_64
export W01_APK_SHA256=REPLACE_WITH_RECORDED_SHA256
bash docs/evidence/issue-123/replay.sh /path/to/app-debug.apk
```

The baseline APK was built from `1176653`; set the APK path and independently recorded digest for each build. The command builds the guest locally with substitutes and remote builders disabled. It verifies the private namespace and device boundaries and removes owned scratch after shutdown. On setup failure after the connection attempt begins, it reports redacted Android status, current and cumulative forwarded proxy connections, and guest SSH acceptances for the expected app key. It does not print the raw logs or key fingerprint.

## Baseline setup result

The ordinary baseline APK launched on API 36 (`BE2A.250530.026.D1`) with private ADB, a disposable guest, and one independently observed live Core terminal. Reusing the W01 setup driver verified the serial-derived host fingerprint and generated a new client public key. After **Save & Connect**, Android showed **Connected** and **Select a session**, but the expected terminal address did not appear before the UI lookup expired. The proxy recorded one forwarded connection that was still open, and the guest logged one successful authentication for the expected app key. These observations rule out a missing transport or rejected key in that run. They do not identify why the terminal was absent. No prompt was sent, and the fixed APK was not driven.

The final diagnostic run reported no remaining processes or TCP listeners in its private namespace and removed the owned scratch. An earlier run needed PID 1 exit to stop a remaining process. Local controls verified that the settled check rejects partial, unfinished, wrong-session, and draft text, and that the proxy counts completed forwarding attempts after they close. These controls do not establish the Android/Pi regression result.
