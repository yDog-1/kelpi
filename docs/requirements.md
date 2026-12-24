# Kelpi requirements

## Product scope

Kelpi is an Android client for coordinating parallel coding agents in Herdr App spaces. Use Kotlin and Jetpack Compose for the app and herdr-kt for the connection to herdr-core over SSH. Use chat for supported Pi interactions and the terminal for direct access to the same live process. Use push notifications to bring the user back when an agent needs attention. These requirements are product goals, not a single release checklist. The [product and host direction](direction.md) defines the initial scope and criteria for adding a host service.

## Herdr App spaces and parallel work

- Show and switch between the same spaces as Herdr App. Use the verified shared identity for spaces and their terminals. Do not substitute Kelpi-only groups and call them compatible.
- Create a space and start or place agent terminals in the intended space through a verified write path. Preserve unrelated changes made by Herdr App. Limit writes to operations with proven interoperability.
- Run two Pi agents on separate tasks, for example in separate Git worktrees. Keep each agent's working directory, chat, current response, and draft distinct. A space organizes the work. It does not isolate files or prevent agents from editing the same worktree.

## herdr-core operation coverage

- List live terminals by their Core identity and switch among compatible Pi chats on the same host. Keep each session's draft and current response separate.
- Expose Core's built-in terminal operations in Android. Start a program in a new terminal with `terminal.run`, end a running program with `terminal.kill`, and remove its finished terminal record with `terminal.rm`. Track gaps in the Core API or SDK.
- Open a live terminal without stopping or replacing its process. Detaching the terminal view or disconnecting Kelpi must neither end a program nor remove its record.
- Keep Core terminal lifecycle separate from Herdr App layout. Prioritize Core operations needed for the parallel workflow over general Core operation coverage.
- Reflect changes made by another Core client. When a selection disappears or changes identity, do not send to the new target using the old selection.

## Pi integration

- Attach to compatible Pi sessions started outside Kelpi without restarting them. Offer terminal access when structured chat is unavailable.
- Allow other herdr clients to operate alongside Kelpi. Reject stale structured actions and do not replay input after reconnecting.
- Add Pi operations to chat as supported interfaces become available. Keep standard extension dialogs in the terminal until their chat handling is verified. Use the terminal for custom extension interfaces.

| Host-side change | Policy |
| --- | --- |
| Run a temporary program | Allowed |
| Install a Pi extension permanently | Allowed on a supported host setup after validation |
| Install a persistent host control service | Allowed when it meets a release need that the on-demand path cannot meet. See the [adoption criteria](direction.md#decide-when-to-add-a-host-service). |

## SSH and connection management

- Maintain simultaneous SSH connections to multiple hosts.
- Support public-key authentication. Password authentication is out of scope.
- Generate SSH key pairs in the app and import existing private keys.
- Store SSH connection profiles and private keys securely across app restarts.

## Background operation

| Event | Expected behavior |
| --- | --- |
| User starts a connection | Connect in the foreground. Start user-visible background operation where supported. |
| User returns to the home screen, switches apps, or turns off the screen | Keep connections open where Android permits. |
| Network access is temporarily interrupted | Reconnect when Android permits. Refresh session state without replaying input. |
| User explicitly exits Kelpi | Close all connections and stop background operation. |
| Device restarts | Do not start background operation until the user launches Kelpi. |

Validate which connection behavior Android allows before committing to an implementation.

## Conversation history

Defer history retrieval, search, and resume UI until after the initial parallel agent workflow. These features require access to retained Pi conversations. A list of live Core terminals is not a conversation archive.

- Cover retained, readable Pi history under known or configured roots, including ended sessions.
- Let users browse and search past conversations.
- Let users resume a past conversation.

## Data retention

| Data | Storage policy |
| --- | --- |
| SSH connection profiles and private keys | Persist securely. |
| App settings and unsent drafts | Persist. |
| Passwords | Do not store. |
| Chat history and tool results | Keep in memory by default. |

Persistent storage of chat data is discouraged, not prohibited. Use it only when the benefit is substantial, such as faster search or reduced network traffic.

## Notifications

Prioritize push for task completion and input waits on the initial supported host. Verify delivery on a locked physical Android device with Kelpi in the background and no live Kelpi SSH connection. A notification opens the intended space and agent after the app reconnects. If the target is gone, show that it is unavailable instead of substituting another agent.

Make push opt-in. Hide task content by default. Let users control what appears on the lock screen and disable delivery. Deduplicate events and document delivery limits. Foreground Android notifications and event recovery after reconnect do not count as push.

| Event | Scope |
| --- | --- |
| Agent task completes | In scope |
| Agent waits for input, such as approval or a reply | In scope |
| An error interrupts processing | In scope |
| Session ends | In scope |
| Terminal emits a BEL notification | In scope |
| Terminal emits an OSC notification | In scope |
| SSH disconnects or reconnection fails | Out of scope for now |
| Pi extension emits a custom notification | Out of scope for now |

## Technical validation

The development team owns these investigations. Treat them as technical work, not questions for the product owner. Do not assume a particular mechanism before validating it.

| Priority | Investigation |
| --- | --- |
| Highest | How to share Herdr App space identity and terminal membership without overwriting desktop changes. |
| Highest | How to start and place two agents with distinct working directories. |
| Highest | How to detect task completion and input waits and deliver push without a live phone SSH connection. |
| High | Which Pi operations have a supported structured interface and which need the terminal. |
| High | Whether the push path or another release goal warrants a persistent host service. |
| Later | Which additional Core operations the supported API and pinned SDK expose. |
| Later | How to retrieve, search, and synchronize retained Pi conversation history. |
| High | How to preserve consistency when other clients operate on the same session. |
| High | How reliably Android can maintain background connections. |
| High | How to detect each supported notification event. |
| Medium | Whether persisting chat data improves search performance or reduces network traffic enough to justify storage. |
| Medium | Which SSH and terminal libraries to use. |
