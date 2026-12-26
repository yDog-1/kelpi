# Kelpi roadmap

The [one-host baseline](#3-after-the-prototype-first-release) is in the ordinary Android launcher. The next product milestone is [parallel implementation in Herdr App spaces](#4-parallel-implementation-in-herdr-app-spaces). Start and steer two agents on separate tasks, then return to the right agent from a push notification. See the [product direction](direction.md) and [requirements](requirements.md) for the scope.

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

- Start a packet once its listed prerequisites pass. Run the space and push probes in parallel. R01 is a public release check, not a prerequisite for development builds, implementation, or merging feature work. Keep each packet's own acceptance checks.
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
| R01 | K03, D01 | One-host release verification | Run the [public release checks](#r01-public-release-checks) for the candidate's one-host baseline. |
| R02 | R01 for publication | Release scope and compatibility notes | Draft the notes during development. Publish tested versions, host setup steps, and known limitations. Verify any optional feature before advertising it. Do not describe untested behavior as supported. |
| R03 | R02 | Official APK distribution | Publish a release-signed APK built from the approved version tag as a GitHub Release asset. Download that asset and verify its release signature and installation on a supported Android device. |

### R01 public release checks

Before tagging, build an installable ordinary debug APK from the release candidate commit with the [pinned production renderer](evidence/s04-view/README.md#prepare-the-production-renderer). Use its ordinary launcher for one smoke check on a representative Android device or emulator and a controlled test host. Do not use the unsigned release APK for this check.

1. Reopen a saved host after a cold start.
2. Attach a second Core client to an existing Pi session. Send one prompt to that session from Kelpi. Confirm that both clients see the response while Kelpi remains connected.
3. Select a session without structured chat and confirm that it opens in the terminal without a chat composer.
4. Disconnect Kelpi. Confirm that Kelpi closes its connection and that a second Core client can still use the original Pi process.

Require evidence for checks that the smoke check does not cover:

- Reject a changed SSH host key before authenticating or running a remote command.
- Keep private keys out of durable plaintext, logs, and backups. Verify backup exclusion with a working restore control. Use the [K02 storage procedure](evidence/k02/backup/README.md#focused-r01k02-ordinary-apk-storage-verification) to test storage with synthetic keys.
- Interrupt a send after Pi accepts it but before Kelpi gets confirmation. Check that Kelpi shows the unknown outcome and reconnects without resending the prompt.
- Verify that saved drafts return only to their original host and session.

Run these checks separately if needed. Reuse a result when it covers the same code path, build configuration, and relevant Android and host behavior. Record why it applies and rerun affected checks when those conditions change. A relay-based result does not establish behavior on the current direct SSH path. Check behavior that depends on the release build type separately. A debug APK does not establish release signing or installation. Use the [R03 download check](releasing.md#verify-the-downloaded-apk) for the published signed APK.

Use isolated disposable resources. Record the commit, APK SHA-256, configuration, and observed outcome. R01 does not require a single uninterrupted test run, a custom runner, or the same full walkthrough on every device. Test differences that affect a support claim, and leave untested configurations out of that claim. If setup fails, record the check as not run.

## 4. Parallel implementation in Herdr App spaces

Keep one supported host. Build on shared Space browsing and parallel chat, then start agents in existing Spaces and add Space creation. Probe push delivery in parallel. General Core operation coverage does not block this milestone.

Herdr App 0.1.21 [syncs its layout in a versioned Core document](https://github.com/herdrdev/herdr-app/blob/v0.1.21/src/mirror_sync.rs#L75-L111). It also [documents a label for terminal placement](https://github.com/herdrdev/herdr-app/blob/v0.1.21/src/SKILL.md#L144-L154). Shared reads, terminal placement, and Space creation have separate evidence and acceptance checks.

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| L01 | None | Herdr App space interoperability probe | On pinned versions, test three operations separately: read existing spaces and resolve their live terminals, start a terminal in an existing space, and create a shared space. Use Herdr App and a second client. Check concurrent edits, stale references, and whether placement requires a running desktop window. Record the access path and upstream gaps for each operation. |
| W01 | L01 read path | Browse shared spaces | Switch between two spaces created in Herdr App and list their live terminals in Kelpi. Refresh after a desktop membership change. After switching spaces or losing a selected terminal, verify that a stale selection cannot send input. |
| HC02 | W01, D01 | Chat for parallel agents | Use two live Pi agents in one space. Send to the second while the first is still running. Verify that both receive only their own prompt and that responses and drafts stay with their original agents when switching. Show which agent is working without opening its chat. Offer the terminal without a composer for unsupported sessions. |
| W02 | HC02, L01 placement path | Start agents in an existing space | From Kelpi, start two Pi agents in an existing space with different user-selected working directories. Herdr App shows both in the intended space. Verify each Pi's actual working directory and open its chat. An uncertain launch is not retried automatically. Detaching or disconnecting Kelpi leaves both agents running. |
| W03 | W02, L01 creation path | Create a shared space | Create a space from Kelpi and verify that it appears in Herdr App with the same identity. Repeat with a concurrent desktop edit. No unrelated change is overwritten. If a conflict prevents creation, report it instead of retrying a stale layout. |
| N05 | None | Push feasibility probe | Set a delivery window before the test. On a locked physical Android device with network access, verify that Kelpi is in the background with no live SSH connection. Complete a real Pi task on the host and deliver one alert within that window without prompt or tool content. Use the [N01 findings](evidence/n01/README.md) to check whether the host exposes a reliable input-wait event. Record the event source, delivery path, and limits. A local notification or a reconnect catch-up does not pass. |
| N03 | D01, S01 | Android notification presentation and settings | Test each configured disclosure level against synthetic events. Hidden content stays hidden in the notification and on the lock screen. |
| N06 | N05, HC02, N03 | Push and return to an agent | Approve the delivery path, payload, retention, and opt-in before adoption. On a locked physical Android device, verify delivery for both task completion and a real input wait with no live Kelpi SSH connection. Verify opt-in, opt-out, lock-screen disclosure, and duplicate suppression. Tap an alert to reconnect and open the original space and agent without replaying input. If the agent has ended or been replaced, show that the original target is unavailable. Document Android permission, force-stop, and offline limits. |
| W04 | W03, N06 | End-to-end operator walkthrough | Use Herdr App on desktop and Kelpi on a physical Android device. Create a shared space, start two agents in separate worktrees, and assign overlapping tasks from chat. Lock the phone with Kelpi's SSH connection closed. Receive a completion or input-wait alert and return to the right agent. Verify that the other agent's work and draft stay intact. |

### Current status

- **L01:** [Shared reads and placement](evidence/l01/README.md) and [creation](evidence/l01/creation.md) have separate host probes. The creation probe observed a conflict and a diagnostic fresh-version write, but did not verify the desktop UI or a later desktop write. It does not establish general safe layout merging.
- **W01:** Read-only Space browsing is merged. The [emulator check](evidence/w01/README.md) covered two Spaces, a membership refresh, and clearing a parked shell selection. A [separate emulator replay with live Pi](evidence/w01/stale-send/README.md) verified that a stale scoped send was refused, the draft survived, and Pi received it once after an explicit send from **All terminals**. These checks did not use physical hardware.
- **HC02:** Parallel chat is merged. The [emulator check](evidence/hc02/README.md) covered overlapping Pi responses, separate drafts, and terminal fallback. That run covered activity from prompts sent by Kelpi. The [external-work follow-up](evidence/hc02/external-working.md) checked an externally started held turn and indicator clearing on API 36. Its refresh-failure step remains unrun.
- **W02:** Not implemented. The [placement follow-up](evidence/w02/README.md) found that launching against a deleted Space recreates it. A fresh read cannot prevent deletion before adoption. Keep launch disabled until a supported path can reject a missing target.
- **W03:** Not implemented. The L01 creation probe is not acceptance of Space creation in Kelpi or concurrent desktop editing. [Herdr App #1800](https://github.com/herdrdev/herdr-app/issues/1800) tracks the layout write contract.
- **N05:** Open. The [host probe](evidence/n05/README.md) sent a completion event to a loopback sink without content. It did not test a push provider, Android, or a locked phone.
- **N03:** The [API 36 synthetic matrix](evidence/n03/README.md#api-36-synthetic-display-matrix-at-21aa540) covered all six events under both disclosure levels in the notification shade and on the collapsed secure lock screen. Expanding on the lock screen opened the shade instead, so expanded lock-screen display remains unverified. The [ordinary-launcher check](evidence/n03/ordinary-launcher-settings.md) verified that both settings entry points use the same preference and that it survives force-stop. The settings do not enable activity delivery.

If Space creation is blocked, keep W03 open and limit the release to verified operations on existing Spaces. If push is blocked, release the verified foreground workflow separately. If only completion alerts pass the N06 delivery, privacy, and return-to-agent checks for that event, describe the release as completion-only. Keep N06 and W04 open until their full checks pass. Partial releases still require R01 and R02. Do not advertise unverified capabilities.

## 5. Later features

Defer broad Core coverage, full tab and pane layout editing, worktree automation, and Pi conversation history. Keep unsupported Pi actions in the terminal. Multi-host connections and background SSH are not prerequisites for one-host push.

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| HC01 | None | Core operation inventory | Refresh the historical inventory against the supported Core and SDK when expanding Core coverage. Record available operations, planned work, and API or SDK gaps. Keep Herdr App layout separate. |
| HC03 | HC01 | General terminal lifecycle | Verify `terminal.run`, `terminal.kill`, and `terminal.rm` from the ordinary app. Ending a program and removing its finished record remain separate actions. A second Core client observes each change. Detaching or disconnecting Kelpi does neither. |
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
| N04 | B02, N01, N02, N06 | Multi-host notification integration | Trigger every supported event across two hosts. Reconnecting does not repeat old notifications. Document unrecoverable events. SSH failures and custom Pi extension notifications remain out of scope. |

## Investigation record

See the [initial feasibility findings](evidence/initial-feasibility.md) for earlier observations and open checks.

- [R03: signed APK distribution](evidence/r03/README.md) passed download, signature, installation, and first-launch checks for the public v0.1.0 APK on an API 36 emulator.
- [HC01: Core operation source inventory](evidence/hc01/README.md) records the schema, SDK calls, Android coverage, and open lifecycle checks for a historical revision.
- [R01 foreground follow-up](evidence/r01/foreground-5cb4094.md) verified one renderer-enabled ordinary APK on API 36. It covered wrong host-key rejection, saved-key reuse, two-client chat, terminal fallback, completed-turn reconnect without replay, and explicit disconnect. An [interrupted-turn check](evidence/r01/interrupted-pi-turn.md) with the same APK recovered a partially streamed Pi reply without another send. A [lost-acknowledgment check](evidence/r01/lost-pi-ack.md) on that APK recovered a Pi reply after the initial acceptance record was withheld. [API 36 storage checks](evidence/r01/storage-api36.md) covered imported-key reuse, scoped file and log scans, and LocalTransport backup exclusion. [Terminal keyboard checks](evidence/r01/keyboard-api36/README.md) covered LatinIME taps and injected key events on both Pi and fallback shell. An [API 26 foreground check](evidence/r01/foreground-api26.md) verified the same APK at the minimum Android version. [API 26 storage checks](evidence/r01/storage-api26.md) verified imported-key reuse, scoped file scans and LocalTransport backup exclusion, but could not establish log continuity. The [API 26 interrupted-turn check](evidence/r01/interrupted-pi-turn-api26.md) recovered the exact partially streamed reply after SSH loss without another send. The [API 26 lost-acknowledgment check](evidence/r01/lost-pi-ack-api26.md) recovered the accepted reply without another send. [API 26 terminal keyboard checks](evidence/r01/keyboard-api26/README.md) verified visible LatinIME taps and injected key events for Pi and shell. Physical-device verification remains open.
- [Ordinary draft recovery](evidence/r01/drafts-api36.md) on the hosted API 36 PR APK restored two unsent drafts to their original sessions on one saved host after process death. Notification disclosure and isolation between different saved hosts remain unverified.
- [Relay-free Pi chat](evidence/r01/relay-free-pi.md) verified prompts to two Pi processes and terminal fallback on an API 36 emulator. It does not establish shared spaces, overlapping runs and draft isolation, or push delivery.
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
