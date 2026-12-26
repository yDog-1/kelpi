# Replay same-terminal Pi replacement from Inbox

This replay uses an ordinary renderer-enabled debug APK, not the synthetic Inbox fixture. It starts two Pi sessions on a disposable SSH guest and opens the first from Inbox. It leaves an unsent draft, exits Pi, and starts a different Pi in the same live Core terminal and shell. It checks the old route, the refreshed Inbox, the replacement composer, session files, and the model request log. It never taps **Send**.

## Run the replay

Use the [shared ordinary APK entry point](../../android-replay/README.md) with the `inbox` scenario. The direct command below also supports the lease-only check.

Review the [Android SDK terms](https://developer.android.com/studio/terms) and use an isolated Linux machine with user, network, PID, and mount namespaces, KVM, Nix, and the tools in the [development shell](../../../../AGENTS.md#set-up-and-run). Follow the [test isolation guide](../../test-isolation.md). The runner creates a private ADB server, a fresh API 36 emulator, and a disposable NixOS guest on loopback without external routes. It uses synthetic sessions and credentials. Do not use a production host or user data.

The runner pins local Nix store paths in `run.sh`. Realize those paths and their build dependencies before running. They match the [W01 replay inputs](../../w01/stale-send/README.md#replay), including the API 36 image and emulator. The offline guest build does not put the host Nix daemon in the private network namespace. The command needs an ordinary debug APK, its expected SHA-256, and its full source commit. A digest identifies the APK bytes, not their provenance. For a new build, prepare the [production renderer](../../s04-view/README.md#prepare-the-production-renderer), build `:app:assembleDebug`, and record the actual commit and digest.

Run from the repository root, without root:

```sh
nix develop --offline --command bash docs/evidence/170/replacement/run.sh /absolute/path/app-debug.apk APK_SHA256 FULL_SOURCE_COMMIT
```

The runner verifies the digest and inspects the APK before creating its isolated lease. It refuses an existing app installation or an unexpected ADB transport. It generates a new SSH key in Kelpi and checks the displayed fingerprint against the guest's console key. It deletes its owned scratch directory on exit, including after failure. Count a pass only if the product checks and both cleanup checks pass and the command exits zero. `--lease-only` checks the lease without installing an APK or testing product behavior. Keep raw logs private and use a fresh lease after a failure.

The replay checks that the old Pi disappears before it starts the replacement. It requires the terminal address, space, shell PID, and shell start ticks to remain the same, while the foreground Pi PID, start ticks, and session ID change. It samples the unavailable route for at least 12 seconds and the refreshed Inbox for at least six seconds. It then explicitly taps the same-terminal row and compares the entire composer value to empty. The UI identifies the row by terminal address. The guest separately verifies the changed Pi identity, the original and replacement session histories, and the requests observed by the loopback model. The second Pi is an unchanged control.

## Recorded result, 2026-12-26

**PASS for the sampled ordinary Inbox flow.** The [issue #192 owner report](https://github.com/yDog-1/kelpi/issues/192#issuecomment-8083688777) records the run. The CI checkout was `a21eec7c21f4ab4ac46d327f7e1a08b5ab67c1b9`, and merged main `12a2c5c` had the same tree, `c6cec85a88ef12199663875a7fbf6db97d98ebb6`. The [#191 CI artifact](https://github.com/yDog-1/kelpi/actions/runs/51889644592/artifacts/17889705894) had SHA-256 `0e2df233a962f6eed8eab8ff2125a0f31a972066668ef5871dcec8d303afbb06`. The Android 16 API 36 x86_64 emulator used build `BE2A.250530.026.D1`. The guest used Core 0.1.23, Herdr App 0.1.21, and Pi 1.10.0 over direct SSH.

| Observation | Result |
| --- | --- |
| Core terminal `t2`, shell PID and start ticks | `900 / 1482`, unchanged |
| Original foreground Pi PID and start ticks | `916 / 1485` |
| Replacement foreground Pi PID and start ticks | `1312 / 12223`, with a different Pi session ID |
| Old chat after original exit and after replacement | **This agent is no longer available.** No composer or Send. Six observations over at least 12 seconds after replacement. |
| Back to Inbox | `t2` returned as a row. The list remained open for at least six seconds, until an explicit tap. |
| Replacement chat | Empty composer, not the original synthetic draft. |
| Host controls | Original history unchanged. Replacement and control histories unchanged across the final UI interaction. Model request log remained empty. |

The ordinary app stayed in the same Android process. The run used an unchanged second Pi as a control. The guest, emulator, private ADB server, and scratch runtime were removed. Namespace cleanup reported no remaining processes or TCP listeners. The promoted replay ran again with the same APK and confirmed the same observations. In that run, `t2` and shell `906 / 1557` remained unchanged when Pi `922 / 1561` was replaced by Pi `1302 / 12952`. The UI showed the unavailable old route in six samples, and both cleanup checks passed with exit zero.

This result does not test a Send during replacement, activity status mapping, the original identity returning after removal, a physical device, or release builds. It is separate from controller and JVM coverage. The [Inbox milestone #170](https://github.com/yDog-1/kelpi/issues/170) remains open for its other work.
