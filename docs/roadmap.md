# Kelpi roadmap

Prove that Kelpi can work with a Pi session it did not start. In parallel, prove that an Android app consuming herdr-kt can connect over SSH. Then integrate one real session on Android before expanding to daily use and release. The [requirements](requirements.md) define scope. This roadmap defines work and dependencies, not dates.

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
| P02 | None | Pi operation inventory | Classify the pinned Pi operations and standard extension dialogs. Give each an expected chat action and an observable outcome. Mark unknown access paths explicitly. |
| P03 | P01 | Native structured-access probe | Test documented Pi interfaces against the running session. Record whether they can receive a structured event and submit supported input without a new Pi process. Compare with fresh RPC startup. |
| P04 | P01 | Host-helper and terminal probe | Compare herdr terminal access with a temporary helper. As one candidate, test whether an idle operator-initiated `/reload` can load a temporary Pi extension. Record intervention, lifecycle effects, and cleanup. Do not permanently install an extension. |
| P05 | P02, P03, P04 | Pi attach decision and evidence | With the winning path, receive a structured event and send one supported input to the original process. Check session and active branch identity. Reconnect without restarting Pi or replaying input. Verify that another client can still operate the session. |
| P06 | P05 | Pi dialog feasibility probe | In the original interactive process, open one selection, input, and confirmation dialog. Show whether a structured client can answer or cancel each once while terminal operation remains available. Record unsupported operations and the upstream interface needed. |
| A01 | None | SDK consumption probe | Consume a pinned herdr-kt AAR in a disposable Android build. If needed, build it from a pinned commit. Record the AAR's minimum Android API and any mismatch with Kelpi's `minSdk`. |
| A02 | A01 | Android SSH foreground probe | Using the consumed AAR and a test key, retrieve real herdr session data on an emulator and a physical device. A trusted host connects and a changed host key is rejected. |
| A03 | A02 | Android lifecycle probe | Exercise two test endpoints through app switching, screen off, network loss and recovery, explicit exit, and reboot. Record device, OS, and power settings. Distinguish keeping a connection open from reconnecting. |

**Pi checkpoint.** Starting another Pi process, resuming a session file, and reading terminal output alone do not pass P05. An operator-assisted attach is evidence for that path only, not transparent attach. If P05 fails, document the limitation and investigate an upstream interface or the smallest Pi extension. An extension that works only for sessions started with it does not close the existing-session requirement. A permanent extension remains undecided until validation. Keep live integration blocked if the requirement is unmet. Android and history probes can continue.

**Android checkpoint.** A02 is the foreground gate for the first app integration. A03 is an independent probe for production background behavior. Do not promise continuous screen-off connectivity based on foreground or emulator tests.

## 2. First end-to-end Android flow

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| S01 | P05, A02 | SDK integration, session boundary, shared test fixture | Resolve any SDK minimum API mismatch before changing Kelpi's build. Define the minimum session identity, input, structured events, and terminal attachment that the proven Pi path provides. A fake can drive the agreed UI scenario. Leave unsupported operations out of the contract. |
| S02 | S01 | Pi adapter | Send a prompt and stream its structured response from the original Pi process via the agreed interface. A second herdr client sees the same session outcome. |
| S03 | S01 | Compose chat view | Drive session selection, sending, and response display against the shared fixture. A user can distinguish sending, receiving, and failure. |
| S04 | S01 | Terminal view | Render and operate a herdr terminal against a test session. Check that reaching the custom interface does not require replacing the session. |
| S05 | S02, S03, S04 | App composition and live verification | On Android, select an externally started session, send a prompt in chat, receive a structured response, switch to terminal and back, and keep the same session. Repeat with another herdr client attached. |

S05 produces a development build with one host and test credentials. It is not a release or a claim of full Pi coverage.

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
| N01 | P05, S01, C01 | Pi notification event mapping | Trigger task completion, an input wait, error interruption, and session end on a test host. Record the event source and what can be recovered after disconnect. |
| N02 | S04 | Terminal notification event mapping | Trigger BEL and OSC in a test terminal. Only supported notification events reach the notification interface. |
| N03 | D01, S01 | Android notification presentation and settings | Test each configured disclosure level against synthetic events. Hidden content stays hidden in the notification and on the lock screen. |
| N04 | B02, N01, N02, N03 | Multi-host notification integration | Trigger every supported event across two hosts. Reconnecting does not repeat old notifications. Document unrecoverable events. SSH failures and custom Pi extension notifications remain out of scope. |

## 4. Release readiness

| ID | Needs | Owned area | Acceptance check |
| --- | --- | --- | --- |
| R01 | S05, C02, C03, K03, B02, H03, N04 | End-to-end release verification | On the supported Android and host versions, rerun the two-client and two-host scenarios, the network recovery and exit checks, history resume, and notification privacy. |
| R02 | R01 | Release scope and compatibility notes | Compare results against the requirements. Publish the tested compatibility range, known limitations, and any explicitly agreed scope changes. Do not label untested behavior as supported. |

## Evidence at planning time

- Pi 1.10.0 answered `get_state` in a newly launched disposable `--mode rpc` process. This verifies the comparison case only, not attachment to a running interactive process. [Pi's extension documentation](https://github.com/earendil-works/pi/blob/v1.10.0/packages/coding-agent/docs/extensions.md) describes `/reload`; the P04 attach path has not been demonstrated.
- The [herdr-kt compatibility record at `d1cf92ff`](https://github.com/yDog-1/herdr-kt/blob/d1cf92ff2b9772fce7d30c1bd3422b0246be2e44/docs/compatibility.md) reports an API 36 emulator SSH test and an SDK minimum API of 26. Kelpi declares `minSdk = 24`. That SDK test does not verify the consumed AAR or background connections in Kelpi.
