# Verify one SSH host across Android background and exit

Run the one-host matrix for [#114](https://github.com/yDog-1/kelpi/issues/114) on a fresh emulator and an explicitly approved physical device. Neither run substitutes for the other. Keep hardware acceptance in #114 and use the [physical results worksheet](physical-results.md) to record that run. The cause of the original v0.3.0 disconnect is unknown.

## Prepare the test

1. Follow [manual test isolation](../test-isolation.md). Build the ordinary launcher with `./gradlew :app:assembleDebug` in the development shell. Record the revision, dirty state, and `sha256sum app/build/outputs/apk/debug/app-debug.apk`. Use the ordinary `jp.ydog.kelpi` APK with the pinned production renderer, not a fixture APK. This check uses the chat UI.
2. Use a fresh AVD and a private ADB server. The [K02 AVD creation and namespace recipe](../k02/saved-connection/production/README.md#create-fresh-avds) and [owned emulator launcher](../k02/saved-connection/emulator-shell.sh) are reusable with `k02saved` and API 36. Run your operator shell in place of the K02 probe command. Use the K02 port and namespace checks, but not its historical APK build, publication step, or instrumentation. For a visible manual run, use a dedicated AVD with the standard tools in the isolation guide. Do not attach to an emulator from another issue. In all device commands below, `device` is an `adb` command array or shell function with the selected server **and** `-s "$SERIAL"` fixed. Verify the serial and build before installing or rebooting.
3. Follow the [relay-free Pi setup](../r01/relay-free-pi.md) and [current host guide](../../../host/README.md). Use a disposable Linux account, private Core runtime, and private key-only `sshd` listener with `LogLevel VERBOSE`. Use ordinary `hc connect` and allow local Unix socket forwarding. Do not use the A02, S07, or R01 relay SSH wrappers as the host for the current app. A02 provides an SSH-only probe; the S07 model handler and A03 TCP cut proxy can be reused separately. Start Core under the dedicated SSH account with its default endpoint. Start interactive Pi in one Core terminal under that account, with this checkout's bridge and a named session file. Keep Core and Pi running during every test, including the Android reboot.
4. On the emulator use `10.0.2.2` for a host loopback listener in the same network namespace. On approved hardware use a dedicated, reachable test LAN endpoint. A USB `adb reverse` mapping is useful for setup, but bypasses Wi-Fi and cellular loss and can vanish on reboot. Do not use it for radio or reboot evidence. Keep the host observer outside the Android network path. Install with `device install app/build/outputs/apk/debug/app-debug.apk`. Verify the fixture host key independently, then save and connect from the visible Kelpi UI with the synthetic client key. Verify a successful baseline prompt before starting the matrix.

### Use a local model with a hold point

On the disposable host, set `WORK` to a private scratch directory and run this from the checkout root. It starts only the synthetic model, not the S07 SSH fixture. Keep it running in its own terminal.

```sh
python3 -B - "$WORK" <<'PY'
import importlib.util, json, sys, threading
from http.server import ThreadingHTTPServer
from pathlib import Path

root = Path(sys.argv[1]).resolve()
spec = importlib.util.spec_from_file_location("s07_model", "docs/evidence/s07/serve.py")
s07 = importlib.util.module_from_spec(spec)
spec.loader.exec_module(s07)
with ThreadingHTTPServer(("127.0.0.1", 0), s07.Model) as server:
    server.root, server.calls, server.call_lock = root, 0, threading.Lock()
    provider = {"baseUrl": f"http://127.0.0.1:{server.server_port}/v1",
                "api": "openai-completions", "apiKey": "synthetic",
                "models": [{"id": "p05-synthetic"}]}
    (root / "models.json").write_text(json.dumps({"providers": {"p05-loopback": provider}}))
    server.serve_forever()
PY
```

Start Pi with `PI_CODING_AGENT_DIR="$WORK"`, `--offline --no-extensions`, `-e /absolute/path/to/host/pi/kelpi-bridge.ts`, `--provider p05-loopback --model p05-synthetic`, and `--session "$WORK/session.jsonl"`. Set that environment in the Core terminal or pass `env PI_CODING_AGENT_DIR=...` to `hc run`. The model writes `model-calls` and `fragment-N` in `WORK`. It sends a first fragment and waits for `touch "$WORK/release-$N"`. Read `N` from the model log, not from the number of taps. Release within the fixture's 300-second limit. If the fragment did not appear, the held-response case did not run.

## Collect three independent views

- **Android:** Record action times in UTC. Run `device logcat -v epoch -s KelpiConnection` and capture a new segment after reboot. Use `device shell dumpsys activity services jp.ydog.kelpi` and the notification UI to witness service start and stop. Look for `activity visible` or `activity hidden`, service start and stop, and numbered `SSH attempt` events. A `CORE_SSH_STREAM_LOST` or `CORE_STATUS_TIMEOUT` event is a local observation, not proof that the network or Pi stopped. Capture the build fingerprint, API, notification permission, battery saver, charging state, screen lock, and network. Note any OEM battery restrictions. Do not clear shared logs.
- **SSH:** Keep the listener log and sample `ss -Htnp state established "( sport = :$PORT )"` on the disposable host. Record the Core transport's peer tuple and server connection identity, not just the number of sockets. Pi and discovery can use separate SSH connections. Correlate with client transport events and an authenticated `hc connect` in the server log or channel trace. If you cannot attribute the connection, mark survival **unknown**. The same notification or cached chat does not prove the same transport. Keep other SSH clients off the listener during measurement.
- **Pi:** Attach a separate local Core client with `hc attach --observe "$TERMINAL"`. Using the same Core endpoint and account, record `hc get --json "$TERMINAL"`, Pi PID, field 22 of `/proc/PID/stat` after parsing past `(comm)`, and the session ID in the first JSONL record of `session.jsonl`. Repeat after each action. The terminal address alone cannot distinguish a replaced process. After exit and reboot, use an interactive local `hc attach "$TERMINAL"` to send a unique peer prompt and observe its reply on the original Pi. Do not send from the peer during the phone's held turn.

For each phone turn, send a fresh exact marker such as `B02-<run>-network` once. Count it in Pi journal records before and after recovery. For Kelpi's structured bridge, count the `kelpi-s02-prompt` custom message for the exact marker. In the synthetic model log, count calls where it is the **latest user message**. Later requests can carry the marker in conversation history, so a raw text search over all model messages overcounts. Expect one journal entry and one model invocation for the accepted held turn. A second entry or invocation fails. These sources show no duplicate execution, not whether a duplicate submission was rejected before reaching Pi. If available, correlate a send and status-only recovery in connection diagnostics; mark wire-level no-replay unverified without request evidence. Do not tap **Send** to recover an uncertain response.

### Check a bridge dispatch audit offline

The optional [checker](check-bridge-audit.py) counts operations at one bridge point during one phone turn. It supplements the independent journal and model counts; those counts do not affect its result.

For a disposable fixture, copy `host/pi/kelpi-bridge.ts` to private scratch space and use that copy for Pi. Adapt the [R01 scratch audit](../r01/lost-pi-ack-1e05ca9.sh) without its lost-ack injection. Add `appendFileSync` to the `node:fs` import. Immediately before `if (request.op === "identity")`, after canonical JSON parsing and version validation, append `request.op` and a newline for every `prompt-v4` and `status` operation. Use a private absolute path. Do not filter by request ID, token, outcome, or identity. Do not log prompt content, request objects, tokens, or identifiers.

Use a fresh operation file for each turn. Capture from before Send through the full recovery observation, including every bridge instance that can receive requests. After capture ends, verify the hook placement, instance coverage, and successful writes. Only then pass `--attest-complete`. Omit the flag if any check is uncertain. The flag records the operator's attestation; the checker cannot prove coverage.

```sh
python3 docs/evidence/b02/check-bridge-audit.py "$WORK/request-ops" --attest-complete
```

The file must contain only the exact byte lines `prompt-v4\n` and `status\n`. Exit 0 means one prompt in an attested complete audit. Exit 1 means more than one prompt, even without attestation. Exit 2 means unverified: missing, malformed, unattested, or no prompt. The checker never prints file contents. Run its synthetic tests with `python3 -B -m unittest discover -s docs/evidence/b02 -p 'test_*.py'`.

The hook includes prompts later rejected by the bridge, but cannot see requests rejected before this point, identify the sender or turn, or establish execution counts. A pass is not a global no-wire-replay claim or B02 hardware acceptance. Record journal and model counts, connection and Pi identity, Android observations, and matrix results separately. Preserve only a redacted summary.

## Run the matrix

Use a fresh marker for each row. Reestablish the baseline between rows that end the connection. Record actual dwell and observation times; for negative checks, observe for at least two minutes and longer than the implementation's longest retry interval if known. Do not report indefinite survival or absence of retries.

| Action | What to verify |
| --- | --- |
| Switch apps. | Leave Kelpi for a different app with a held turn. Release while Kelpi is hidden, then return. Check whether the original transport survived or was replaced, the same Pi settled the turn, and the result is available. |
| Turn off the screen and lock. | Verify the screen is off and the device is locked. Release a held turn while locked, then unlock and return. Record the same checks as for app switching. An emulator with no configured lock covers screen off only. Keep a separate result for forced Doze. |
| Interrupt Android networking. | After the first response fragment, leave Kelpi running and disable all active device routes. On hardware, use airplane mode and check that Wi-Fi did not stay on. Confirm Android lost the route while Core and Pi stayed usable locally. Release the response while offline, restore the original network, and observe reconnection before interacting with Kelpi if Android permits it. Verify the original host pin and Pi identity, fresh data, and no duplicate turn. If transport never actually dropped, report survival and repeat with a deterministic cut. If the UI requires **Reconnect** to check an uncertain turn, record that separately from transport reconnection. |
| Disconnect or exit explicitly. | Use the product's control, not Home, Recents, force-stop, or Android's **Active apps** stop button. If Disconnect and Exit are separate controls, test both. Verify that Kelpi closes its SSH sockets, removes its foreground service and notification, and does not reconnect after restoring network or reopening the UI without **Connect**. The local client must still be able to use the original Pi. |
| Reboot Android while connected. | Start from an active connection and keep the host running. Read `device shell cat /proc/sys/kernel/random/boot_id` before and after the reboot. Use `device reboot` for an in-place restart. If you cold-start the same AVD with its userdata retained and snapshots disabled, report that separately. Check SSH, service state, and notification before launch, including after keyguard dismissal. Open the saved profile without tapping **Connect**. Observe it idle for at least two minutes while independently checking reachability. Then tap **Connect** and verify that the pinned host authenticates Kelpi and returns fresh Core data. Verify the original Pi still works and no previous turn replays. |

For the reboot check, probe the saved SSH endpoint from Android without ADB reverse. Send a unique, non-authenticating probe identifier so the listener can distinguish each probe from Kelpi traffic. Start the idle timer only after Android receives the SSH banner and the listener logs the probe. Repeat the probe during the observation. Check for any other new listener connections, including unauthenticated ones. If the original network needs manual reconnection, restore it before launching Kelpi and record how it returned. If the route is unavailable during the observation or the listener cannot attribute the connections, record the affected observation as blocked.

For a deterministic emulator transport loss, place [the A03 loopback proxy](../a03/proxy.py) in front of the disposable SSH listener: `Proxy(PORT, "normal")`, then `controller(proxy)`. Point the saved profile at `10.0.2.2:<proxy.port>` and pin the real server key. Send `cut\n` to the local control socket, require `cut:N` with `N > 0`, and record `proxy.events`; send `restore\n` to allow new connections. Label this a TCP cut, not Android network loss. Never stop Core, Pi, or the shared `sshd` to simulate it.

Record one row per device and action with dwell, Android service state, original or replacement SSH transport, Pi identity, journal and model counts, outcome, and limits. Separate **blocked** from **failed**. Remove only the assigned test profile or app, fixture keys, reverse mappings, and owned processes and AVD. Preserve a redacted summary, not private keys, fixture JSON, or raw captures.

## Replay a secure-lock TCP cut on API 36

Use the [ordinary APK replay prerequisites](../android-replay/README.md#run-a-scenario). Run this command from the repository root with the path, digest, and recorded source revision of a trusted ordinary APK. Keep the replay output private.

```bash
nix develop --offline --command bash -euc '
  source docs/evidence/android-replay/inputs.sh
  load_replay_inputs
  export ANDROID_HOME="$W01_SDK" W01_APK_SHA256="$2"
  bash docs/evidence/w01/stale-send/replay.sh "$1" live
' -- "$apk" "$apk_sha256"
```

The replay uses a fresh emulator and a disposable SSH guest with a live Pi. It interrupts Android SSH through a TCP proxy over ADB reverse. It does not disable Android network routes. Require a zero exit status, `PRODUCT PASS`, `NAMESPACE CLEANUP PASS`, and `SCRATCH CLEANUP PASS`. Record each observation independently if the replay stops early.

## Android rules to check against the build

- On Android 12 and later, apps targeting API 31 or higher generally cannot [start a foreground service from the background](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start). Start it from the visible user-initiated connect flow and [promote it with a notification](https://developer.android.com/develop/background-work/services/fgs/launch). Check a reconnect within an already running service separately from starting a new service.
- For a target of API 34 or higher, [declare the service type and permissions](https://developer.android.com/develop/background-work/services/fgs/service-types). The app targets API 36. If the build uses `specialUse`, check `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, and the `android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE` explanation. Play reviews special use. Do not label an interactive SSH session `dataSync` just to obtain a service. Android 15 applies a [time limit to background data sync](https://developer.android.com/develop/background-work/services/fgs/timeout).
- On API 33 and later, [`POST_NOTIFICATIONS`](https://developer.android.com/about/versions/13/changes/notification-permission) is not required to launch a foreground service. The service still supplies a notification. If permission is denied, look in **Active apps**, not just the drawer. Android's [Task Manager Stop](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping) stops the whole process without callbacks. It is not the app's explicit disconnect action.
- [Doze can suspend network access](https://developer.android.com/training/monitoring-device-state/doze-standby). Screen off is not evidence of Doze, and a foreground service does not guarantee a live socket. For a separate idle test on the assigned device, record `dumpsys deviceidle` and use the official force-idle and reset procedure. Verify recovery after idle ends. Do not add a battery exemption just to pass.
- Android's boot-start exceptions are not product requirements. Kelpi does not rely on them to restart SSH. Record what the installed build does after a real Android reboot, not just after an activity relaunch.

## Verification so far

- [Secure-lock TCP replay](secure-lock-tcp.md) checks the ordinary renderer-enabled APK against a live Pi on an isolated API 36 emulator.
- [#127](https://github.com/yDog-1/kelpi/pull/127) covers an emulator reboot with a reachable host after manual Wi-Fi recovery. The guest ran a Core shell, not Pi.
- [#130](https://github.com/yDog-1/kelpi/pull/130) covers [restoring an already completed Pi reply](../r01/automatic-ssh-reconnect.md) after automatic SSH reconnect. It does not cover a secure lock or a turn that completes while SSH is down.

On 2026-12-24, an early debug build ran on an isolated API 36 x86-64 emulator with a key-only OpenSSH fixture and a disposable Core shell. Appium drove the ordinary launcher. The independent observer compared the established Core SSH tuple and shell PID.

| Action | Observation |
| --- | --- |
| Home for 4 seconds, then screen off for 5 seconds | The foreground service and the same Core SSH tuple survived both checkpoints. The shell was still live with the original PID. This run did not use a secure screen lock or force Doze. |
| TCP cut while hidden | The proxy closed the established stream. When the proxy accepted connections again, Kelpi established a different SSH connection without returning to the app. The shell PID was unchanged. This was not a device radio test. |
| In-app Disconnect | The foreground service and SSH sockets were gone. Neither returned during the next 12 seconds. The shell stayed live. Unit tests separately cover cancellation during a pending retry. |
| Android reboot | The service was absent after the boot ID changed. The emulator lost its route to the test host, so this did not verify the no-restart case with a reachable host. |

This fixture did not run interactive Pi. The `coreReplacement*` unit tests exercise the production connection owner with scripted Core and Pi streams. They verify status-only recovery of the original turn, rejection of a replacement Pi with reused terminal or PID, and preservation of edits to the draft. A physical Android device was visible on USB but unavailable to ADB. This run did not cover live Pi or hardware acceptance.

Recovery is limited to the current mobile connection. If Pi can no longer confirm the old turn, Kelpi keeps it unconfirmed and does not send it again. Disconnect ends that recovery state. A fresh Connect starts a new mobile connection.

### PR #115: notification permission and Disconnect

On 2026-12-24, Appium UiAutomator2 drove the ordinary debug APK built from the sources in `9663001`. The tested APK SHA-256 was `638e3bf601a5df12cf2d5fc56d1969db2b840507a57cfad0537b7f913cb98c99`.

The test used a fresh API 36 x86-64 AVD with private ADB in a loopback-only namespace with USB devices hidden. The saved profile used an ADB reverse mapping and a cut proxy in front of the disposable [A02 SSH fixture](../a02/fixture.py). Kelpi generated the client key, and the operator verified and pinned the fixture host key. The independent host observer used `ss`, the OpenSSH listener log, and a local `hc` client. This fixture ran a Core shell, not Pi. The reverse mapping tests deterministic TCP loss, not radio loss.

| Action | Observation |
| --- | --- |
| Grant on a fresh install with SSH already connected. | No Android prompt appeared on launch or **Save & Connect**. **Connection notification** → **Allow notifications** opened the Android prompt. After **Allow**, the drawer showed Kelpi's **Disconnect** action. The same Core SSH peer tuple and foreground service remained active. The earlier APK without the repost still had no drawer notification 12 seconds after grant. |
| Cut TCP, then tap **Disconnect** in the drawer while Kelpi shows **Reconnecting…**. | The proxy closed one established stream. Appium tapped the System UI action during retry attempt 3. The app log recorded cancellation and service stop. Kelpi returned to **Disconnected**, and the drawer notification disappeared. After the proxy reopened, a two-minute watch found no established SSH socket, new listener connection, new Android attempt, or foreground service. The fixture shell stayed live. |
| Deny on a separate clean install, then use the app to connect and disconnect. | Android recorded the denial. With permission still denied, **Connect** established SSH and ran the foreground service. The drawer had no Kelpi action. In-app **Disconnect** closed the sockets and removed the service within one second. A private ADB transport interruption required reattaching UiAutomator2 and restoring the reverse mapping before this successful **Connect** and **Disconnect** check. |

The operator removed the reverse mapping, AVD, private ADB, proxy, and SSH fixture. This focused check does not replace the full matrix, the physical-device run, or live Pi verification.

### Reboot with an emulator gateway: blocked

The ordinary debug APK built from `1176653` had SHA-256 `116443b62457a2eaadaf5d4b7aba5c9824b79311f6286e5eb825915b3e5e3a7e`. A fresh, isolated API 36 emulator connected to a disposable SSH/Core guest through `10.0.2.2`, without ADB reverse. Kelpi listed the Core shell, and the guest authenticated Kelpi's generated client key. The fixture ran a Core shell, not Pi.

After Android rebooted, a device-side TCP probe reported `Network is unreachable` for the entire 180-second observation window. The run did not establish that Kelpi stays disconnected after reboot while the host is reachable, or that an intentional **Connect** works afterward. Namespace and scratch cleanup passed. The physical-device run remains pending.

### PR #127: isolated reboot retry, blocked

On 2026-12-25, a fresh API 36 x86-64 emulator used the APK with SHA-256 `116443b62457a2eaadaf5d4b7aba5c9824b79311f6286e5eb825915b3e5e3a7e`. The APK was taken from the prior baseline output; this run did not rebuild it. The emulator and disposable SSH/Core VM ran in private user, network, PID, and mount namespaces. The Android endpoint was `10.0.2.2`, with no ADB reverse. The guest ran a Core shell, not Pi.

Before installing Kelpi, a diagnostic guest reboot changed the Android boot ID from `bc46daa7-3159-453c-bb30-c4b31ab65fe2` to `cfc7747d-ed1e-4cd5-86b4-ebe2cd65f8da`. At 01:46:56 UTC, Android showed loopback only and no default network. At 01:47:05 UTC, `wlan0` had an address and the route to `10.0.2.2` used Android's Wi-Fi routing table. A device-side probe received the disposable SSH server banner. The guest SSH log identified the probe as `B02IndependentProbe`. Cold boot also reached the guest over Wi-Fi. This comparison does not explain why an earlier baseline stayed unreachable for 180 seconds, and it does not attribute that failure to the APK.

Kelpi then verified the guest host fingerprint, connected with its generated key, and listed the Core shell. The product reboot began at 01:49:35 UTC and changed the boot ID from `cfc7747d-ed1e-4cd5-86b4-ebe2cd65f8da` to `ef55e2b6-ec95-47c5-993a-93ea48070822`. At 01:50:06 UTC, the locked device showed no matching Kelpi service record or visible TCP socket to the guest. Android had no default network. The route remained unavailable through the probe window, including after unlock at 01:51:09 UTC. The test stopped without a postboot **Connect**.

The single service and socket sample does not establish that Kelpi would remain idle with a reachable host. That run did not verify the two-minute reachable-host observation or intentional postboot **Connect**. It did not test a physical device, live Pi, or turn replay. Namespace checks reported no remaining processes or TCP listeners, and the per-run scratch directory was removed.

A separate cold-restart attempt started the Android emulator and disposable Core guest, but preflight could not verify the emulator console listener's ownership or the guest journal observer's readiness. It stopped before APK installation or a power cycle. This was a setup blocker, not evidence of an Android route or Kelpi failure. Namespace and scratch cleanup passed.

### PR #127: reachable-host reboot after manual Wi-Fi recovery

On 2026-12-25, the ordinary debug APK built from `b9ad9fa` had SHA-256 `116443b62457a2eaadaf5d4b7aba5c9824b79311f6286e5eb825915b3e5e3a7e`. A fresh API 36 x86-64 AVD used a private ADB server and a disposable OpenSSH guest with Core 0.1.23. Both ran in a loopback-only network namespace. Kelpi used `10.0.2.2` without ADB reverse. The guest ran a Core shell, not Pi.

Before installing Kelpi, neither an in-place reboot nor a cold start of the same AVD restored the route automatically during its probe window. Android reported Wi-Fi enabled and `AndroidWifi` visible, but no default network. Joining `AndroidWifi` through `cmd wifi connect-network AndroidWifi open` restored the `wlan0` route and the SSH banner. This control reproduced the route loss without Kelpi installed.

With Kelpi connected, `adb reboot` changed the Android boot ID. The route was still unavailable after keyguard dismissal. Without launching Kelpi, the operator joined the same `AndroidWifi` network. Android then received the SSH banner through `wlan0`, and the guest logged the tagged probe.

The saved profile showed **Disconnected** after launch. The operator left it idle for 125 seconds before tapping **Connect**. The guest logged 11 tagged probes from route recovery through the end of the watch and no other new SSH connections. Android logged no Kelpi SSH attempts. Nine samples with the saved profile open showed no Kelpi service or notification.

After the operator tapped **Connect**, Android logged foreground-service startup and a successful SSH attempt. The pinned host accepted Kelpi's generated key, and Kelpi listed the live Core shell. The shell address and PID matched the baseline.

This emulator run verifies that Kelpi stayed idle while the host was reachable and connected on request. It does not verify automatic Wi-Fi recovery, physical-device behavior, live Pi, or turn replay. Cleanup removed the app, AVD, disposable guest, and per-run captures and keys. No TCP listeners remained in the private namespace before it exited.
