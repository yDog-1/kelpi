# Kelpi product and host direction

Kelpi helps you coordinate parallel coding agents on Android. Organize the work in the same spaces you use in Herdr App. Use chat to steer compatible Pi agents, open the same terminal when chat cannot handle an interaction, and use push notifications to return to an agent that needs attention. The existing one-host connection and chat flow is the starting point.

## Choose the first connection path

Start with SSH and herdr-kt for the terminal. Probe a small extension inside Pi for structured chat. Use a temporary SSH helper if the Android client needs one to reach the extension. Do not build a separate persistent host service for this milestone.

| Path | Decision |
| --- | --- |
| Direct herdr terminal access | Keep it as the supported path for unconfigured sessions and unsupported chat actions. Do not infer chat state from terminal text or send a chat prompt as terminal keystrokes. |
| Pi extension with an on-demand SSH helper | First structured-chat candidate. Test a supported launch setup that loads the extension before the user opens Kelpi. Test an operator-initiated `/reload` separately for an already-running Pi that is safe to reload. Do not reload automatically. |
| Native Pi interface | Prefer it if Pi exposes structured access to the original interactive process, including supported input and session identity. Track the upstream interface for third-party dialogs separately. |
| Persistent per-user host control service | Revisit when the simpler path fails a specific user workflow that process-independent host state can solve. Use the same SSH trust boundary. Do not expose a new public listener by default. |

A Pi extension can expose live Pi state. A host control service can discover compatible sessions and retain events while the phone is away. The service cannot make an unmodified interactive Pi expose structured events or resolve an unrelated extension's dialog. Use an upstream Pi interface or an in-process bridge for those capabilities.

## Define the first release

Support sessions started independently of Kelpi on a tested host setup. If a session does not support structured chat, show that before the user sends anything and offer its terminal. Keep standard and custom extension UI in the terminal until a chat client can answer or cancel each supported dialog without racing the terminal. Treat resuming a saved conversation as a separate action from attaching to a live process.

Ship the one-host foreground flow first. Require strict SSH host-key verification and secure credential storage for release. After a disconnect, refresh current state and never resend input automatically. If Kelpi cannot tell whether a prompt arrived, say so.

## Prioritize the parallel agent workflow

1. Verify which space and terminal membership operations Herdr App lets Kelpi share safely. Core 0.1.23 has no dedicated spaces, tabs, or panes RPCs. Check the intended supported Herdr App and Core versions. Use supported interfaces where available. If there is no safe write path, keep any verified integration read-only and record the upstream work needed. Do not present a Kelpi-only space or read-only preview as shared space management.
2. Open existing agents from their shared spaces. Verify that chat input, responses, and drafts stay with the right live agent. Start two agents in an existing space before adding space creation. Let the user select existing working directories, such as separate Git worktrees. Defer worktree automation, full desktop layout editing, and Core operations that this workflow does not need.
3. Notify the user when an agent finishes a task or waits for input. Open the matching space and agent when the user taps the notification. Start the push feasibility probe alongside the space work. A foreground notification and an event shown after reconnect are useful, but neither meets the push goal.

Keep the first workflow to one supported host. Defer general Core operation coverage, past conversation retrieval, and multi-host operation until after this milestone.

## Decide when to add a host service

Add a persistent service only when a planned release needs a capability that the on-demand path fails in a real test. Prototype the smallest service that addresses that failure and rerun the same test.

- **Discovery and recovery.** Compare reconnecting to the same compatible Pi after the phone and SSH helper exit. Add a supervisor only if discovery or recovery cannot meet the supported workflow using the existing Core and a fresh helper. If the failure is missing Pi access, change the Pi setup or pursue an upstream interface instead.
- **Push delivery.** Test how the host can emit agent events when Kelpi has no SSH connection. Compare an event source that runs with the agent with a separate host collector. Verify delivery on a locked physical device with network access. Review any external delivery path, payload, retention, and opt-in before adoption. Do not expose prompt or tool content in push payloads for the initial workflow.
- **Missed-event recovery.** If reconnect must report events that occurred while the phone was offline, test a bounded host event log. Restart the collector, reconnect the phone, and check that retained events arrive once and gaps are visible. A host log recovers events after reconnect. It does not deliver push by itself.
- **History search.** Add a persistent index only if a representative test shows an agreed search or traffic budget is missed by an on-demand search. Decide what the index stores, for how long, and how users clear it before adoption.

Any proposed service should run as the SSH user without elevated privileges and expose only the operations Kelpi needs. Require explicit install and removal, a compatible version handshake, and bounded retention. Keep prompt and tool content out of service logs by default. Treat the host service as a deployment choice, not a second owner of Pi session state.

Use the [roadmap](roadmap.md) for acceptance checks, the [requirements](requirements.md) for broader product goals, and the [initial feasibility findings](evidence/initial-feasibility.md) for the evidence behind these decisions.
