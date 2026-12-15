# Kelpi requirements

## Product scope

Kelpi is a native Android client for Pi sessions managed by herdr-core. Use Kotlin and Jetpack Compose for the app and herdr-kt for the connection to herdr-core over SSH. The chat view is the primary interface. Users can switch to a terminal view. Kelpi must not require a dedicated persistent server on the host.

## Pi integration

- Aim to make every operation Pi provides available from the chat view.
- Attach to existing Pi sessions started outside Kelpi without restarting them.
- Allow other herdr clients to operate alongside Kelpi without interference.
- Support standard Pi extension dialogs for selection, text input, and confirmation in the chat view.
- Let users operate custom extension interfaces in the terminal view.

| Host-side change | Policy |
| --- | --- |
| Run a temporary program | Allowed |
| Install a Pi extension permanently | Decide after technical validation |
| Install a dedicated persistent server | Not allowed |

## SSH and connection management

- Maintain simultaneous SSH connections to multiple hosts.
- Support public-key authentication. Password authentication is out of scope.
- Generate SSH key pairs in the app and import existing private keys.
- Store SSH connection profiles and private keys securely across app restarts.

## Background operation

| Event | Expected behavior |
| --- | --- |
| User launches Kelpi | Start background operation. |
| User returns to the home screen or switches apps | Keep connections open. |
| Screen turns off | Aim to keep connections open. |
| Network access is temporarily interrupted | Reconnect automatically. |
| User explicitly exits Kelpi | Close all connections and stop background operation. |
| Device restarts | Do not start background operation until the user launches Kelpi. |

Validate which connection behavior Android allows before committing to an implementation.

## Conversation history

- Cover all Pi conversation history, including ended sessions.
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

Support notifications from every connected host. Users control what information appears in notifications.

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
| Highest | How to obtain structured access to an already-running Pi session without restarting it. |
| Highest | How to perform every Pi operation from the chat view. |
| Highest | Whether a Pi extension is necessary and what minimum responsibilities it would have. |
| High | How to retrieve, search, and synchronize Pi conversation history. |
| High | How to preserve consistency when other clients operate on the same session. |
| High | How reliably Android can maintain background connections. |
| High | How to detect each supported notification event. |
| Medium | Whether persisting chat data improves search performance or reduces network traffic enough to justify storage. |
| Medium | Which SSH and terminal libraries to use. |
