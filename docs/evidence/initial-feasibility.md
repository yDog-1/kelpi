# Initial feasibility findings

This record describes observations, source findings, and open questions. It does not set product requirements or mark a roadmap checkpoint complete. See the [requirements](../requirements.md) for product goals and the [product and host direction](../direction.md) for current decisions.

## Tested versions and scope

The host probes used Linux x86-64, Pi `1.10.0`, and herdr-core `0.1.23`. They used disposable sessions, synthetic history and input, and a model fixture on loopback. They did not use a production model, SSH, or the Android app. The Android build probe used herdr-kt [`d1cf92ff`](https://github.com/yDog-1/herdr-kt/tree/d1cf92ff2b9772fce7d30c1bd3422b0246be2e44), a separate Android consumer, and a scratch copy of Kelpi `e7c75b9`. The excerpts below omit temporary paths and synthetic identities unless they help explain the check.

## Structured access to a running Pi

**Observed locally.** The probe started interactive Pi under herdr with a synthetic saved conversation. It recorded the PID, process start time, session ID, and current leaf. It added a temporary Pi extension after startup and ran `/reload` from the terminal while idle. The probe submitted a prompt over a private Unix socket and observed Pi's structured response events from the loopback model. It reopened the socket to check the settled state, then removed the extension and reloaded again.

- The original PID, process start time, session ID, and branch leaf were unchanged immediately after reload. Fresh `--mode rpc` returned a different session ID.
- The extension observed `input` with source `extension`. For the model prompt, it recorded the text deltas `kelpi-` and `mock-response`, followed by one settle event. The response appeared in the original terminal. Reopening the socket showed the same settled run and leaf without resubmitting input.
- A separate herdr CLI invocation could read the terminal and rename the session. Removing the extension and reloading removed its socket without ending Pi.

**Source findings.** [Pi RPC](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/rpc.md) starts its own process with JSON on stdin and stdout. Opening a saved session in that process does not attach to a live interactive process. No documented native attach interface was found in this version. [The extension lifecycle](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/extensions.md#ctxreload) rebuilds extensions on reload; a live PID does not imply that extension state, pending UI, or child work survived. Extension discovery also depends on launch options and project trust.

**Not established.** The socket probe polled structured snapshots locally. It did not test SSH reconnection during a response, a lost acknowledgment, an attached second viewer, or unassisted attachment to an unconfigured Pi. A host service outside Pi does not by itself supply the missing Pi interface. Compare supported extension startup, assisted reload, and any future native attach using the same original-process and reconnect checks.

## Dialogs and terminal coexistence

**Observed locally.** A temporary extension opened a standard confirmation in real interactive Pi. Core reported `idle → blocked → idle`, including the `permission` kind and the synthetic title. This verified that a pending confirmation can affect status. It did not test structured answers or cancellation for dialogs owned by other extensions.

**Source findings.** Pi's [`ui_prompt_start` and `ui_prompt_end` events](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/extensions.md#L697-L714) do not provide a stable dialog ID, choices, or a resolver. The [interactive dialog stack](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/src/modes/interactive/interactive-mode.ts#L2948-L3073) handles completion internally. RPC dialog replies belong to RPC mode. RPC `get_commands` also omits interactive built-ins, so it is not a full operation inventory. Core's [framed attach](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#attach-streams) provides terminal output, input, resize, and focus. An observer cannot type or resize; writable viewers share the PTY and active size ownership.

**Not established.** A sender cannot safely treat a successful transport write as proof that Pi accepted input on the intended branch. Verify disposition after a lost acknowledgment and test terminal and remote actions competing for the same prompt. For dialog parity, verify selection, text input, and confirmation for an unrelated extension, including the case where the terminal answers first.

## Retained history and resume

**Observed locally.** Core read a synthetic branched session file while interactive Pi had it open. After that Pi process exited cleanly, a new `pi --session <path> --mode rpc` opened the same file and session ID, returned the current branch, and left the abandoned branch on disk. This proved resume from retained history, not attachment to the live process or safe concurrent writes.

**Source findings.** Pi stores [branched JSONL](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/session-format.md), accepts custom session directories, and can run with `--no-session`. It can move a [live branch pointer in memory](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/src/core/session-manager.ts#L1612-L1631) without appending an entry. The last record on disk does not always identify the live branch. Core [`file.read`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/crates/herdr-core/src/files.rs) takes a known path and limits file and response size. It does not discover custom roots or recover history Pi never saved.

**Not established.** Enumerating a user's configured roots, reading during concurrent appends, and search latency and traffic on representative histories remain untested. Compare on-demand host search with any proposed index before adding retention.

## Live notifications and gaps after reconnect

**Observed locally.** Real Pi negotiated OSC 7501 with Core. The confirmation produced `blocked`; runs against the loopback fixture produced `done` and `error`. Framed attach DATA carried standalone BEL and OSC 9, 777, and 99. During a deliberate detach, the fixture emitted an error status and an OSC alert, then moved to `done`. On reconnect, Core reported a `done` snapshot and visible screen text, not the intervening error or OSC alert. A later program exit produced a live `finished` event.

**Source findings.** Core's [event protocol](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/schema/README.md#events) resynchronizes with current state instead of replaying changes made while offline. Pi's [status reporter](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/src/modes/interactive/program-status-reporter.ts) can report status for work other than a user prompt, such as compaction. `finished` is program exit, not a Pi conversation switch. BEL may terminate an OSC sequence, and Pi uses OSC `9;4` for progress. A notification parser must distinguish these from alerts and avoid treating first paint as new output.

**Not established.** The probe did not display Android notifications or test a screen-off phone. It did not measure retained event recovery from a persistent host collector. A host log could recover captured events on reconnect. It would not deliver a timely alert while the phone cannot run or connect.

## Android AAR and SSH

**Observed in scratch builds.** The pinned SDK built and published an Android AAR to a temporary Maven repository. A separate consumer built an instrumentation APK with Kotlin `2.4.21` and Android Gradle Plugin `9.2.0`. The Kelpi scratch build failed at `minSdk = 24`. Changing only `minSdk` to `26` exposed the Kotlin `2.2` metadata incompatibility. The package rename from Kelpi `e7c75b9` to `ae8229c` did not change those build settings.

```text
uses-sdk:minSdkVersion 24 cannot be smaller than version 26 declared in library
The binary version of its metadata is 2.4.0, expected version is 2.2.0.
```

**Existing upstream evidence.** The pinned [herdr-kt compatibility record](https://github.com/yDog-1/herdr-kt/blob/d1cf92ff2b9772fce7d30c1bd3422b0246be2e44/docs/compatibility.md) reports SSH with a pre-pinned host key, RSA-SHA2, and a framed `server.status` call on an API 36 emulator. Its consumer check was a codec check, not end-to-end SSH through Kelpi. The pinned [SSH credential interface](https://github.com/yDog-1/herdr-kt/blob/d1cf92ff2b9772fce7d30c1bd3422b0246be2e44/src/jvmAndroidMain/kotlin/jp/ydog/herdr/kt/transport/ssh/SshCredentials.kt) takes private-key file paths. A signer or byte-array interface is a possible SDK change, not a proven secure storage path.

**Not established.** Test the consumed AAR against real session data on an emulator and physical device, including rejection of a changed host key. Verify that a stored private key does not leave a durable plaintext copy or appear in backups or logs.

## Android background behavior

**Platform constraints, not device results.** Android [Doze](https://developer.android.com/training/monitoring-device-state/doze-standby) can restrict network access. On apps targeting Android 15 or later, a [`dataSync` foreground service](https://developer.android.com/develop/background-work/services/fgs/timeout) has a shared six-hour background budget per 24-hour period, reset when the app comes to the foreground. Android 13 and later can [stop the whole app from Task Manager](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping) without an app callback. A foreground service alone does not establish uninterrupted SSH connectivity or reliable notification delivery.

**Not established.** Test two hosts on physical hardware under app switching, ordinary screen-off, forced Doze, network loss, explicit exit, and reboot. Record the device, OS, and power settings. Report separately whether the original connection survived, whether a new connection restored the session, or whether the session remained unavailable.
