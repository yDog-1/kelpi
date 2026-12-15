# Kelpi requirements

## Product scope

Kelpi is a native Android client for Pi sessions managed by herdr-core. Use Kotlin and Jetpack Compose for the app and herdr-kt for the connection to herdr-core over SSH. The chat view is the primary interface. Users can switch to a terminal view. These requirements are product goals, not a single release checklist. The [product and host direction](direction.md) defines the first release and when to revisit a host control service.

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

Aim to support live notifications from connected hosts. Users control what information appears in notifications. Do not promise delivery or recovery for events that occur while disconnected until a tested path exists.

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
| Highest | How to obtain structured access to compatible, already-running Pi sessions without restarting them. |
| Highest | Which Pi operations have a supported structured interface and which need the terminal. |
| Highest | Which tasks require a Pi extension, and whether any release goal warrants a persistent host service. |
| High | How to retrieve, search, and synchronize Pi conversation history. |
| High | How to preserve consistency when other clients operate on the same session. |
| High | How reliably Android can maintain background connections. |
| High | How to detect each supported notification event. |
| Medium | Whether persisting chat data improves search performance or reduces network traffic enough to justify storage. |
| Medium | Which SSH and terminal libraries to use. |
