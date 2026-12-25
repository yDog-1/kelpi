# Verify work started by a second Core client

This recipe is a follow-up to the [HC02 two-chat check](README.md). The results below cover held work, clearing, and a controlled refresh failure. The failure check used one Pi and a fallback shell, not two Pi agents.

Use a fresh API 36 emulator and a private Core runtime on a disposable SSH guest. Follow the [isolation guide](../test-isolation.md), [host setup](../../../host/README.md), and [W01 Space procedure](../w01/README.md). The [W01 live Pi replay](../w01/stale-send/README.md) lists its pinned guest and emulator inputs. Use the pinned versions and paths from the original HC02 check. Build the ordinary launcher and record the commit, renderer configuration, APK hash, Android version, and host component versions. Do not use real credentials or existing sessions.

1. Follow the HC02 model and agent preparation steps. Create one Space with two live Pi terminals, Alpha and Beta, with separate agent directories. Record their Core addresses and process identities. Confirm that the model fixture is listening on loopback.
2. Connect Kelpi to the disposable host. Open the Space list, but do not open either Pi chat. Attach an independent interactive Core client with `hc attach ALPHA_ADDRESS` on the guest.
3. In the attached Pi terminal, submit `HC02AlphaPrompt`. Before the fixture's four-minute hold expires, confirm through `hc get ALPHA_ADDRESS` that Alpha reports `app=pi` and `state=working`. Wait for Kelpi's refresh. Check that Alpha's row shows **Core: Pi working** and Beta's does not. Do not open Alpha's chat to trigger the display.
4. Create `$scratch/release-alpha`. Confirm through Core that Alpha is no longer working. After a fresh Kelpi refresh, check that **Core: Pi working** disappears from Alpha. A `done` status does not prove task success.
5. For the selective failure check, hold a new turn. In a private W01 fixture copy, have the existing JSON-RPC relay replace successful `terminal.list` responses with JSON-RPC error `-32603` while a scratch flag is present. Preserve the response IDs and forward unrelated calls unchanged. With the flag still set, verify the same connection can complete `server.status`, the Pi is still working, and its row remains visible without the marker. Remove the flag and verify a successful list on that connection while the turn is still held. The marker should return. Release the turn and verify it clears. A transport disconnect does not substitute for this check.
6. Check `$scratch/requests.jsonl` for the synthetic prompt. Record the observations and any deviations here. Stop the emulator, disposable SSH guest, Core, and fixture. Remove the disposable credentials and scratch data.

## One-Pi selective refresh-failure result at `91579a1`

The targeted check passed on 2026-12-25. A clean local build of `91579a1` used the pinned renderer and `nix develop --offline -c ./gradlew --offline :app:assembleDebug`. The ordinary APK passed `check-apk.py --product-renderer`; its SHA-256 was `fec3be2779d3e861d69e91baaaa44b32295fb654b484752b69547be7eb748b2a`. The lease used the Android 16 API 36 x86_64 image `BE2A.250530.026.D1`, emulator 37.3.9, Core 0.1.23, Herdr App 0.1.21, Pi 1.10.0, and herdr-kt 0.3.0.

| Checkpoint | Android observation | Independent fixture observation |
| --- | --- | --- |
| Before the fault | The Pi row showed **Core: Pi working** without opening its chat. | A guest `hc send` started the turn; Core showed the Pi working and the loopback model held its response. |
| While the fault was armed | The same row remained visible without the marker. | Core still showed the Pi working. The proxy recorded two injected `terminal.list` errors and a successful `server.status` after the first error on the same connection. |
| After fault removal | The marker returned. | A successful `terminal.list` used the same connection while the original turn was held. |
| After release | The marker cleared. | Independent `hc get` showed the Pi no longer working. The fixture found one matching model request and the expected response in the original session. |

The scratch relay matched request and response IDs and checked the connection and order. The Core CLI and Android UI were observed separately; SDK-decoded values were not instrumented. This was one Pi and a fallback shell, not a repeat of the two-Pi attribution check or a transport disconnect test.

The W01-adapted runner used private namespaces, loopback-only routing, and an owned ADB server and emulator. An earlier run reached the marker and recovery observations but did not pass an unrelated shell-helper assertion. After correcting that helper, a fresh lease exited zero. Both leases reported cleanup with no remaining processes or TCP listeners in their private namespaces.

## API 36 held-turn result

A W01-adapted disposable lease passed the held-turn and clear checks on 2026-12-25. It used an ordinary renderer-enabled debug APK with SHA-256 `f45f9f52f90ef5218569c9cbd0703a57982bb5573da0eebe924bc4793baa786b`, supplied from a dirty worktree based on `2c9a91e`. A later successful build log exists, but it does not independently bind the APK to that source. The ordinary APK inspection passed. The run used Android 16 API 36 x86_64 image `BE2A.250530.026.D1`, emulator 37.3.9, Core 0.1.23, Herdr App 0.1.21, Pi 1.10.0, and herdr-kt 0.3.0.

The temporary adapter used a private NixOS SSH guest and a loopback model. It created two Pi processes in one Space with distinct directories and session files. It did not set `PI_PROGRAM_STATUS` or inject status. An independent `hc send` submitted `HC02AlphaPrompt` to Alpha. The loopback model recorded that prompt and held the real Pi turn. Core reported Alpha terminal `t2`, PID 903, as `app=pi`, `state=working`, while Beta terminal `t3`, PID 941, remained `idle`.

Without selecting either terminal, the ordinary Space list showed **Core: Pi working** in Alpha's row and no working marker in Beta's row. The captured UI bounds placed Alpha's address and indicator within its clickable row, separate from Beta's row. After release, Alpha's Pi session contained the fixture response. Core reported Alpha `done` and Beta `idle`, and the next list capture showed no working marker on either row. The `done` status is not proof of semantic task success.

The passing lease exited 0. It uninstalled Kelpi, stopped Core, removed the ADB reverse, and stopped the emulator and guest. Its private namespace check found no remaining processes or TCP listeners. It removed the owned scratch. The host Nix daemon was outside the namespace, and Nix store outputs may remain. An earlier fresh lease stopped before connecting Kelpi because its temporary driver timed out entering the SSH port. That attempt produced no product result and also reported namespace and scratch cleanup. The passing run used a new lease and the established W01 port-entry routine.

The guest authorized Kelpi's disposable key for ordinary SSH command execution without a forced command. The guest and credential were discarded. The release, response, and request checks were combined in one SSH command, so their individual exit codes were not recorded. The log contained each expected result. Raw UI XML and screenshots were deleted with the lease scratch; the retained hierarchy-derived geometry cannot be checked against the original pixels. Sanitized local results are in `/tmp/kelpi-hc02-evidence.332AbVlZ/`.

The held-turn result does not cover the recipe's refresh-failure step, physical devices, push, notifications, or recovery of transitions missed between snapshots. Core CLI status and Android UI were observed separately; the run did not instrument the SDK's decoded values. See [N01](../n01/README.md) for status limits.

## Clean-commit API 36 replay

On 2026-12-25, a fresh W01-adapted lease passed the held-turn and clear checks using commit `9a34a46db42689696e724ef30c305cc0bcf235d2`, which includes the #153 merge. Before the run, the tracked worktree was clean and the local build completed `:app:assembleDebug`, `:app:testDebugUnitTest`, and `ktlintCheck` with exit 0. The frozen ordinary debug APK had SHA-256 `2a3b339cdfe0b867628406d201569bb8d7e3625c7cfe74b8b00bb875652baa6f` and passed the ordinary APK inspection. These records associate the APK with the clean local build; they are not an independent reproducible-build proof. The [hosted build and Debug JVM tests](https://github.com/yDog-1/kelpi/actions/runs/51762596319) and [Actions-lock check](https://github.com/yDog-1/kelpi/actions/runs/51762596336) passed on the same commit. The tested APK was the local build, not a downloaded CI artifact.

The lease used Android 16 API 36 x86_64 image `BE2A.250530.026.D1`, emulator 37.3.9, Core 0.1.23, Herdr App 0.1.21, Pi 1.10.0, and herdr-kt 0.3.0. It created two live Pi processes in one Space with separate agent directories and session files. It did not set `PI_PROGRAM_STATUS` or inject status. An independent guest `hc send` submitted `HC02AlphaPrompt`; the loopback model recorded exactly one matching request. Core reported Alpha `t2`, PID 903, as `app=pi`, `state=working` before and after the UI capture, while Beta `t3`, PID 941, remained `idle`.

Without opening either chat, the ordinary Space list showed **Core: Pi working** in Alpha's row and no marker in Beta's row. After the model release, the release, response, and request checks each exited 0. Alpha's Pi session contained `Alpha first fragment; Alpha final response`. Core then reported Alpha `done` and Beta `idle`, and the list showed no working marker on either row. `done` does not prove semantic task success.

The lease exited 0 after uninstalling Kelpi and stopping the fixture, emulator, and guest. It verified private user, network, PID, and mount namespaces, private `/tmp`, loopback-only networking, and the private ADB listener's ownership. Cleanup reported no remaining processes or TCP listeners in the private namespace and removed its scratch. The host Nix daemon was outside that namespace, and Nix store outputs may remain. Raw UI XML and screenshots were deleted with the scratch; retained row geometry is not independently inspectable against the original pixels. Only sanitized observations were retained.

The selective `terminal.list` error check with a live Core transport was not run in this replay. Core CLI and Android UI were observed separately; SDK-decoded values were not instrumented. The run does not establish physical-device, push, notification, or missed-transition behavior.
