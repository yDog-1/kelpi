# Kelpi roadmap

The [one-host baseline](#3-after-the-prototype-first-release) is in the ordinary Android launcher. The next product milestone is [built-in Core coverage](#4-built-in-core-coverage): switch between live Pi chats and manage the underlying Core terminals. Defer retrieval of past Pi conversations. See the [product direction](direction.md) and [requirements](requirements.md) for the scope.

## 1. Completed prototype

[S06](https://github.com/yDog-1/kelpi/pull/38) added the separate development launcher. [S07](https://github.com/yDog-1/kelpi/pull/41#issuecomment-7752447598) passed the operator walkthrough below on a private Android emulator. Keep the [S05 replay](evidence/s05/README.md) as a regression check.

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| S06 | S05 | Launchable one-host development build | Launch the prototype from Android without a test runner. Use one developer-provisioned endpoint on a disposable SSH host, a pinned host key, and a disposable test credential. List existing Core sessions. Reject a wrong host key before issuing a remote command. Keep the prototype entry point and test configuration out of ordinary debug and release builds. |
| S07 | S02, S06 | Repeatable foreground flow and manual verification | Run the prototype walkthrough below on Android with a second herdr client attached. Verify that the chat and terminal use the same Pi process and session. |

The prototype is complete when another developer can follow the [S06 setup](evidence/s06/README.md) and run this walkthrough without the replay driver. Use one private emulator and one controlled test host. Start Pi with the supported extension before opening Kelpi.

1. Select the existing Pi session. Send two successive prompts and watch both responses stream.
2. Switch to the same terminal and back. Open a session without the extension and check that it offers terminal access without a chat composer. Keep standard dialogs and custom Pi interfaces in the terminal.
3. Interrupt a send before Kelpi can confirm its outcome. Check that Kelpi shows the uncertainty. Reconnect explicitly and verify that Kelpi checks the original run without resending the prompt. Automatic recovery after a full network outage is out of scope.
4. Disconnect in Kelpi. Check that Kelpi closes its own connections and the second herdr client can still use the original session.

Record the APK, the tested Android and host versions, the setup and cleanup steps, and the limits of the run.

Use the pinned SDK and renderer. Provision the disposable test credential outside the app UI. Keep it out of the repository and APK, and remove it during cleanup. Do not use real keys. Production credential storage and a persistent host service are outside this milestone.

## Run the work in parallel

- Start a packet once its prerequisites pass. Finish the one-host release notes separately from the Core operation inventory. Prioritize built-in Core work over the later Pi history features.
- Use one PR and one worktree per packet. Branch from main after prerequisites merge. Competing probes use separate scratch directories and synthetic sessions on hosts the developer controls.
- A packet owns the area named in its row and its tests. Use a separate directory under `docs/evidence/` for each packet's evidence. Keep changes to shared build files or app wiring in integration PRs. If two packets need the same wiring, land it in one PR before the other uses it. Route a shared contract change through its owner before changing consumers.
- Check behavior in tests and run the real interface named in the acceptance check. A fake is useful for parallel UI work, but does not pass a live integration checkpoint. For manual checks, [reuse an isolated test setup](evidence/test-isolation.md) and record setup failures separately from product results. For performance-sensitive work, record the baseline, workload, metric, and fail threshold before comparing implementations. Keep a rerunnable probe and its results with the packet.
- Review user-facing interaction changes before merging them. Passing a packet does not set repository-wide merge policy or approve a release.

## 2. Prototype foundations and prior evidence

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| P01 | None | Pi test fixture | Pin Pi and Core. Start an interactive Pi session outside Kelpi and capture the process and session identity. A second herdr client can observe the same disposable session. |
| P02 | None | First-flow operation inventory | Classify session selection, prompt submission, response streaming, reconnect, and terminal switching. Record which operations and dialogs stay in the terminal. |
| P03 | P01 | Native structured-access probe | Test documented Pi interfaces against the running session. Record whether they can receive a structured event and submit supported input without a new Pi process. Compare with fresh RPC startup. |
| P04 | P01 | Pi bridge and SSH helper probe | Test an extension loaded by a supported launch setup and use a temporary SSH helper if needed. Compare with an idle operator-initiated `/reload`. Record installation, intervention, lifecycle effects, and cleanup for each path. |
| P05 | P02, P03, P04 | Pi attach decision and evidence | Over SSH, send one prompt to the original Pi process and stream its structured response. Check process, session, and branch identity before writing. Drop the connection after Pi accepts input but before its acknowledgment arrives, then test a separate drop during streaming. Reconnect with a fresh helper, recover the response, and verify no input replay. Repeat with a second attached herdr viewer. |
| A01 | None | SDK consumption and toolchain decision | Build a disposable Kelpi consumer with a pinned herdr-kt AAR. Resolve the minimum Android API and Kotlin metadata mismatches without suppressing compatibility checks. Record the chosen API and toolchain. |
| A02 | A01 | Android SSH foreground probe | Using the consumed AAR and a test key, retrieve real herdr session data on an emulator and a physical device. A trusted host connects and a changed host key is rejected. |

**Pi checkpoint.** A compatible session starts outside Kelpi with the supported extension. Starting a new Pi process, resuming a session file, or reading terminal output alone does not pass P05. The operator-assisted reload probe only covers that attach path. Revisit a persistent host service only under the [adoption criteria](direction.md#decide-when-to-add-a-host-service).

### First end-to-end Android flow

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| S01 | P05, A02 | SDK integration, session boundary, shared test fixture | Use the toolchain proven in A01. Define the minimum session identity, input, structured events, and terminal attachment that the proven Pi path provides. A fake can drive the agreed UI scenario. Leave unsupported operations out of the contract. |
| S02 | S01 | Pi adapter | Send a prompt and stream its structured response from the original Pi process via the agreed interface. A second herdr client sees the same session outcome. |
| S03 | S01 | Compose chat view | Drive session selection, sending, and response display against the shared fixture. A user can distinguish sending, receiving, and failure. |
| S04 | A02 | Terminal view | Render and operate a herdr terminal on Android without replacing the session. Drive a custom interface and a session that provides no structured chat. |
| S05 | S02, S03, S04 | App composition and live verification | On Android, select a compatible session started outside Kelpi, send a prompt in chat, receive a structured response, switch views, and keep the same session. Repeat with another herdr client attached. Interrupt a send and show an unknown outcome if unconfirmed. Reconnect without resending it. |

S05 produces a development build with one host and test credentials. The [Android app replay](evidence/s05/README.md) covers the startup-configured Pi, terminal fallback, and interrupted-send recovery. It is not a release or a claim of full Pi coverage.

## 3. After the prototype: first release

Keep the release focused on one foreground host. The production credential path does not block S06 or S07. The [credential store and backup tests](evidence/k02/README.md) do not replace live SSH integration. The [draft store test](evidence/d01/README.md) does not replace wiring the app to the store.

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| K01 | A02 | SSH key generation and import | A generated key and an imported key each authenticate against an isolated test host. Password login stays unsupported. |
| K02 | A02 | Host profile and credential storage | Trusted host identity and credentials survive an app restart. Changed host keys are rejected. Confirm the AAR does not require a durable plaintext copy. Private keys do not appear in logs or backups. |
| K03 | K01, K02, S05 | SSH setup UI and wiring | Add a host in Kelpi, generate or import a key, connect, and reopen the saved connection after restart. |
| D01 | S01 | Settings and draft storage | App settings and unsent drafts survive process death and restart. Drafts remain associated with the correct host and session. Chat history and tool results stay memory-only by default. |
| R01 | S07, K03, D01 | First-release verification | On supported Android devices and host setups, verify the one-host flow, strict host-key checks, secure key storage, two-client coexistence, terminal fallback, reconnect without replay, and explicit disconnect. |
| R02 | R01 | Release scope and compatibility notes | Publish tested versions, host setup steps, and known limitations. Verify any optional feature before advertising it. Do not describe untested behavior as supported. |
| R03 | R02 | Official APK distribution | Publish a release-signed APK built from the approved version tag as a GitHub Release asset. Download that asset and verify its release signature and installation on a supported Android device. |

## 4. Built-in Core coverage

Keep one foreground host for this milestone. Use the supported Core version as the reference for the operation list. Classify each operation as available in Kelpi, planned, or blocked by a Core API or SDK gap. A Pi conversation archive is outside this milestone.

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| HC01 | R01 | Core operation inventory | Record the supported Core's built-in operations and the API and SDK calls available for each. Mark existing Android coverage and record API and SDK gaps. Keep Herdr App layout separate from Core operations. |
| HC02 | HC01 | Live chat switching | On one host, switch between two different live Pi processes that support structured chat. Send one prompt to each and verify that responses and unsent drafts stay with the selected sessions. Open a terminal without structured chat and verify that it offers terminal access without a composer. |
| HC03 | HC01 | Terminal lifecycle | From the ordinary app, start a program in a new terminal with `terminal.run`. End it with `terminal.kill` and remove the finished record separately with `terminal.rm`. A second Core client observes each change. Verify that detaching or disconnecting Kelpi does not end the program or remove its record. |

## 5. Later features

The one-host release and the Core coverage milestone do not depend on these packets. Defer Pi conversation retrieval, search, and resume UI until after Core coverage. Keep unsupported Pi actions in the terminal. Foreground evidence does not establish screen-off connectivity or delivery of missed notifications.

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| L01 | HC01 | Herdr App layout interoperability probe | Determine how Herdr App stores spaces, tabs, and panes, and whether Kelpi can share a layout without overwriting changes made by another client. Do not assume Core exposes layout operations. |
| P06 | P05 | Pi dialog feasibility probe | In the original interactive process, open one selection, input, and confirmation dialog. Show whether a structured client can answer or cancel each once while terminal operation remains available. Record unsupported operations and the upstream interface needed. |
| C01 | P06, S01 | Pi dialog mapping | Represent selection, input, confirmation, cancellation, and a dialog resolved by another client. Keep unsupported dialog actions out of chat until the probe finds a working path. |
| C02 | C01 | Compose dialog view | Complete or cancel each standard dialog from chat on Android. A dialog answered in the terminal is dismissed without submitting a second reply. |
| C03 | P02, S05 | Pi operation coverage outside standard dialogs | Drive the remaining operation inventory on the supported Pi versions. Verify chat actions and terminal fallback for custom extension UI. Record gaps instead of claiming parity. |
| A03 | A02 | Android lifecycle probe | Exercise two test endpoints through app switching, screen off, network loss and recovery, explicit exit, and reboot. Record device, OS, and power settings. Distinguish keeping a connection open from reconnecting. |
| B01 | A03, S01 | Per-host connection lifecycle | Run two connections on a physical device. Interrupt one and recover it without interrupting the other or replaying user input. |
| B02 | B01, K03 | Android background and exit behavior | Verify app switching, screen off, network recovery, explicit exit, and reboot on supported devices. Exit stops all connections and reboot does not start Kelpi. Report screen-off limits. |
| H01 | P01 | Host history access probe | Enumerate and read live and ended Pi conversations on a test host. Establish how to identify a conversation and how to resume it without confusing it with live attachment. |
| H02 | H01, S01 | History query and resume logic | Browse, search, and resume fixture conversations, including ended sessions. Measure search latency and traffic before considering a persistent index. |
| H03 | H02, S05 | History UI and wiring | Browse, search, and resume real host conversations from Android. Reconnect and check that the result still refers to the selected conversation without duplicate entries. |
| N01 | P01 | Pi notification event mapping | Probe Core terminal status for task completion, an input wait, error interruption, and program exit. Record what the baseline distinguishes and what can be recovered after disconnect. Use Pi bridge events later where status alone is ambiguous. |
| N02 | S04 | Terminal notification event mapping | Trigger BEL and OSC in a test terminal. Only supported notification events reach the notification interface. |
| N03 | D01, S01 | Android notification presentation and settings | Test each configured disclosure level against synthetic events. Hidden content stays hidden in the notification and on the lock screen. |
| N04 | B02, N01, N02, N03 | Multi-host notification integration | Trigger every supported event across two hosts. Reconnecting does not repeat old notifications. Document unrecoverable events. SSH failures and custom Pi extension notifications remain out of scope. |

## Investigation record

See the [initial feasibility findings](evidence/initial-feasibility.md) for earlier observations and open checks.

- [R03: signed APK distribution](evidence/r03/README.md) passed download, signature, installation, and first-launch checks for the public v0.1.0 APK on an API 36 emulator.
- [HC01: Core operation source inventory](evidence/hc01/README.md) records the schema, SDK calls, Android coverage, and open lifecycle checks. R01 remains pending.
- [P01: interactive Pi fixture](evidence/p01/README.md) records same-session observation by a second local Core client.
- [P02: first-flow operation inventory](evidence/p02/inventory.md) distinguishes documented operations from those that still need a live probe or stay in the terminal.
- [P03: native Pi access](evidence/p03/README.md) found no documented structured access to the original interactive process and demonstrated fresh RPC as a separate process.
- [P04: Pi extension lifecycle](evidence/p04/README.md) verified local structured identity access after startup installation and after an idle operator-assisted reload.
- [P05: original-process recovery over SSH](evidence/p05/README.md) verified response recovery without input replay after lost acknowledgment and mid-stream disconnects. Both cases passed with a separate herdr observer attached.
- [P06: standard dialogs in interactive Pi](evidence/p06/README.md) verified terminal answers and cancellations for selection, input, and confirmation. Pi 1.10.0 exposes lifecycle notifications but no documented resolver for an observer of an existing interactive dialog. Keep these dialogs in the terminal.
- [A01: Android SDK consumption](evidence/a01/README.md) records a successful disposable consumer build against the pinned AAR at minSdk 26.
- [A02: Android SSH foreground probe](evidence/a02/README.md) passed on an Android 16 emulator and a Samsung SCV45 running Android 12. Both retrieved real session data from a trusted host and rejected its changed host key.
- [H01: retained Pi history](evidence/h01/README.md) verified reads of live and ended fixtures and resumed the ended fixture in a new process.
- [N01: Pi status and reconnect](evidence/n01/README.md) verified local status transitions and showed that a fresh snapshot does not replay missed transitions.

P05 used a disposable Pi session with the extension loaded at startup. S05 exercised that setup through the Android fixture. The [S07 walkthrough](evidence/s07/README.md) exercised it from the separate launcher.
