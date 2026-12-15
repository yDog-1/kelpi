# Kelpi roadmap

Prove that Kelpi can work with a compatible Pi session started independently of the app. In parallel, prove that an Android app consuming herdr-kt can connect over SSH. Then verify one host on Android before expanding the release scope. The [product and host direction](direction.md) defines the first release. The [requirements](requirements.md) describe broader goals.

## Run the work in parallel

- Start `P01`, `P02`, and `A01` independently. The tables are in dependency order, not merge order. Start any packet once its prerequisites pass.
- Use one PR and one worktree per packet. Branch from main after prerequisites merge. Competing probes use separate scratch directories and synthetic sessions on hosts the developer controls.
- A packet owns the area named in its row and its tests. Use a separate directory under `docs/evidence/` for each packet's evidence. Keep changes to shared build files or app wiring in integration PRs. If two packets need the same wiring, land it in one PR before the other uses it. Route a shared contract change through its owner before changing consumers.
- Check behavior in tests and run the real interface named in the acceptance check. A fake is useful for parallel UI work, but does not pass a live integration checkpoint. For performance-sensitive work, record the baseline, workload, metric, and fail threshold before comparing implementations. Keep a rerunnable probe and its results with the packet.
- Review user-facing interaction changes before merging them. Passing a packet does not set repository-wide merge policy or approve a release.

## 1. Feasibility probes

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| P01 | None | Pi test fixture | Pin Pi and Core. Start an interactive Pi session outside Kelpi and capture the process and session identity. A second herdr client can observe the same disposable session. |
| P02 | None | First-flow operation inventory | Classify session selection, prompt submission, response streaming, reconnect, and terminal switching. Record which operations and dialogs stay in the terminal. |
| P03 | P01 | Native structured-access probe | Test documented Pi interfaces against the running session. Record whether they can receive a structured event and submit supported input without a new Pi process. Compare with fresh RPC startup. |
| P04 | P01 | Pi bridge and SSH helper probe | Test an extension loaded by a supported launch setup and use a temporary SSH helper if needed. Compare with an idle operator-initiated `/reload`. Record installation, intervention, lifecycle effects, and cleanup for each path. |
| P05 | P02, P03, P04 | Pi attach decision and evidence | Over SSH, send one prompt to the original Pi process and stream its structured response. Check process, session, and branch identity before writing. Drop the connection after Pi accepts input but before its acknowledgment arrives, then test a separate drop during streaming. Reconnect with a fresh helper, recover the response, and verify no input replay. Repeat with a second attached herdr viewer. |
| P06 | P05 | Pi dialog feasibility probe | In the original interactive process, open one selection, input, and confirmation dialog. Show whether a structured client can answer or cancel each once while terminal operation remains available. Record unsupported operations and the upstream interface needed. |
| A01 | None | SDK consumption and toolchain decision | Build a disposable Kelpi consumer with a pinned herdr-kt AAR. Resolve the minimum Android API and Kotlin metadata mismatches without suppressing compatibility checks. Record the chosen API and toolchain. |
| A02 | A01 | Android SSH foreground probe | Using the consumed AAR and a test key, retrieve real herdr session data on an emulator and a physical device. A trusted host connects and a changed host key is rejected. |
| A03 | A02 | Android lifecycle probe | Exercise two test endpoints through app switching, screen off, network loss and recovery, explicit exit, and reboot. Record device, OS, and power settings. Distinguish keeping a connection open from reconnecting. |

**Pi checkpoint.** Starting another Pi process, resuming a session file, and reading terminal output alone do not pass P05. A session started outside Kelpi with a supported Pi extension qualifies for the first release. Operator-assisted attach is evidence only for that path. An unconfigured session gets terminal access. If P05 fails, keep structured chat blocked and identify whether the failure is missing Pi access or a host lifecycle problem. A persistent host service is a candidate only under the [adoption criteria](direction.md#decide-when-to-add-a-host-service). Terminal, Android, history, and live-notification probes can continue.

**Android checkpoint.** A02 is the foreground gate for the first app integration. A03 is an independent probe for production background behavior. Do not promise continuous screen-off connectivity based on foreground or emulator tests.

## 2. First end-to-end Android flow

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| S01 | P05, A02 | SDK integration, session boundary, shared test fixture | Use the toolchain proven in A01. Define the minimum session identity, input, structured events, and terminal attachment that the proven Pi path provides. A fake can drive the agreed UI scenario. Leave unsupported operations out of the contract. |
| S02 | S01 | Pi adapter | Send a prompt and stream its structured response from the original Pi process via the agreed interface. A second herdr client sees the same session outcome. |
| S03 | S01 | Compose chat view | Drive session selection, sending, and response display against the shared fixture. A user can distinguish sending, receiving, and failure. |
| S04 | A02 | Terminal view | Render and operate a herdr terminal on Android without replacing the session. Drive a custom interface and a session that provides no structured chat. |
| S05 | S02, S03, S04 | App composition and live verification | On Android, select a compatible session started outside Kelpi, send a prompt in chat, receive a structured response, switch views, and keep the same session. Repeat with another herdr client attached. Interrupt a send and show an unknown outcome if unconfirmed. Reconnect without resending it. |

S05 produces a development build with one host and test credentials. The [Android app replay](evidence/s05/README.md) covers the startup-configured Pi, terminal fallback, and interrupted-send recovery. It is not a release or a claim of full Pi coverage.

## 3. Daily-use features

These packets can proceed on separate branches. Attach and session identity changes belong to the Pi adapter owner. The integration packets verify the real app after the separate changes land.

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| C01 | P06, S01 | Pi dialog mapping | Represent selection, input, confirmation, cancellation, and a dialog resolved by another client. Keep unsupported dialog actions out of chat until the probe finds a working path. |
| C02 | C01 | Compose dialog view | Complete or cancel each standard dialog from chat on Android. A dialog answered in the terminal is dismissed without submitting a second reply. |
| C03 | P02, S05 | Pi operation coverage outside standard dialogs | Drive the remaining operation inventory on the supported Pi versions. Verify chat actions and terminal fallback for custom extension UI. Record gaps instead of claiming parity. |
| K01 | A02 | SSH key generation and import | A generated key and an imported key each authenticate against an isolated test host. Password login stays unsupported. |
| K02 | A02 | Host profile and credential storage | Trusted host identity and credentials survive an app restart; changed host keys are rejected. Confirm the AAR does not require a durable plaintext copy. Private keys do not appear in logs or backups. |
| K03 | K01, K02, S05 | SSH setup UI and wiring | Add a host in Kelpi, generate or import a key, connect, and reopen the saved connection after restart. |
| B01 | A03, S01 | Per-host connection lifecycle | Run two connections on a physical device. Interrupt one and recover it without interrupting the other or replaying user input. |
| B02 | B01, K03 | Android background and exit behavior | Verify app switching, screen off, network recovery, explicit exit, and reboot on supported devices. Exit stops all connections and reboot does not start Kelpi. Report screen-off limits. |
| D01 | S01 | Settings and draft storage | App settings and unsent drafts survive process death and restart. Drafts remain associated with the correct host and session. Chat history and tool results stay memory-only by default. |
| H01 | P01 | Host history access probe | Enumerate and read live and ended Pi conversations on a test host. Establish how to identify a conversation and how to resume it without confusing it with live attachment. |
| H02 | H01, S01 | History query and resume logic | Browse, search, and resume fixture conversations, including ended sessions. Measure search latency and traffic before considering a persistent index. |
| H03 | H02, S05 | History UI and wiring | Browse, search, and resume real host conversations from Android. Reconnect and check that the result still refers to the selected conversation without duplicate entries. |
| N01 | P01 | Pi notification event mapping | Probe Core terminal status for task completion, an input wait, error interruption, and program exit. Record what the baseline distinguishes and what can be recovered after disconnect. Use Pi bridge events later where status alone is ambiguous. |
| N02 | S04 | Terminal notification event mapping | Trigger BEL and OSC in a test terminal. Only supported notification events reach the notification interface. |
| N03 | D01, S01 | Android notification presentation and settings | Test each configured disclosure level against synthetic events. Hidden content stays hidden in the notification and on the lock screen. |
| N04 | B02, N01, N02, N03 | Multi-host notification integration | Trigger every supported event across two hosts. Reconnecting does not repeat old notifications. Document unrecoverable events. SSH failures and custom Pi extension notifications remain out of scope. |

## 4. Release readiness

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| R01 | S05, K03, D01 | First-release verification | On supported Android devices and host setups, verify the one-host flow, strict host-key checks, secure key storage, two-client coexistence, terminal fallback, reconnect without replay, and explicit disconnect. |
| R02 | R01 | Release scope and compatibility notes | Publish tested versions, host setup steps, and known limitations. Run the applicable daily-use packet before advertising its feature. Do not describe untested behavior as supported. |

## Investigation record

See the [initial feasibility findings](evidence/initial-feasibility.md) for earlier observations and open checks.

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

P05 used a disposable, startup-configured Pi session on one test host. With P05 and A02 complete, S01 and S04 can start in parallel. A03 can also start and does not block the first end-to-end flow.
