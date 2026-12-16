# Kelpi product and host direction

Kelpi aims to cover the built-in functions of herdr-core as a chat-first Android client. Use chat for compatible live Pi sessions and keep the same terminal within reach. The first release starts with one foreground host and sessions that already exist. It is the starting point for broader Core coverage, not the end of the product scope.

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

## Prioritize built-in Core operations

After the one-host baseline, make it possible to work across live sessions without leaving Kelpi. Prioritize switching between compatible Pi chats, then expose built-in terminal operations through Android controls. Keep terminal access for sessions without structured chat and for Pi actions that chat cannot handle.

Use the supported Core API to decide what Kelpi can expose. Record gaps when an operation is missing from that API or the pinned SDK. Do not treat a terminal workaround as proof of native UI coverage. Herdr App spaces, tabs, and panes are client layout state, not layout operations in herdr-core 0.1.23. Investigate sharing those layouts separately.

Browsing, searching, and retrieving past Pi conversations are separate from listing live Core terminals or attaching to one. Defer the history work until after built-in Core coverage. Multi-host operation, background connectivity, and mobile notifications do not gate that coverage. Do not promise screen-off connectivity or delivery of alerts missed during disconnection.

## Decide when to add a host service

Add a persistent service only when a planned release needs a capability that the on-demand path fails in a real test. Prototype the smallest service that addresses that failure and rerun the same test.

- **Discovery and recovery.** Compare reconnecting to the same compatible Pi after the phone and SSH helper exit. Add a supervisor only if discovery or recovery cannot meet the supported workflow using the existing Core and a fresh helper. If the failure is missing Pi access, change the Pi setup or pursue an upstream interface instead.
- **Missed-event recovery.** If reconnect must report events that occurred while the phone was offline, test a bounded host event log. Restart the collector, reconnect the phone, and check that retained events arrive once and gaps are visible. A host log recovers events after reconnect. It does not push notifications to a sleeping or disconnected phone. Timely offline alerts need a separately approved delivery path and privacy policy.
- **History search.** Add a persistent index only if a representative test shows an agreed search or traffic budget is missed by an on-demand search. Decide what the index stores, for how long, and how users clear it before adoption.

Any proposed service should run as the SSH user without elevated privileges and expose only the operations Kelpi needs. Require explicit install and removal, a compatible version handshake, and bounded retention. Keep prompt and tool content out of service logs by default. Treat the host service as a deployment choice, not a second owner of Pi session state.

Use the [roadmap](roadmap.md) for acceptance checks, the [requirements](requirements.md) for broader product goals, and the [initial feasibility findings](evidence/initial-feasibility.md) for the evidence behind these decisions.
