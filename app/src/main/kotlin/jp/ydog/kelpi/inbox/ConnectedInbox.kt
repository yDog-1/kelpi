package jp.ydog.kelpi.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.R
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.ChatRoute
import java.util.UUID

private data class OpenedAgent(
    val key: InboxAgentKey,
    val chat: ChatController?,
)

@Composable
internal fun ConnectedInbox(
    hosts: Map<UUID, InboxHost>,
    onBack: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var opened by remember { mutableStateOf<OpenedAgent?>(null) }
    val agent = opened
    BackHandler { if (agent == null) onBack() else opened = null }
    Column(Modifier.fillMaxSize().imePadding()) {
        if (agent == null) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.inbox_browser)) }
            val snapshots = hosts.values.map { host -> key(host.profile.id) { host.inboxSnapshot() } }
            val emptyStates = snapshots.map { it.emptyState }
            InboxScreen(
                entries = snapshots.flatMap { it.entries },
                onOpen = { key -> opened = OpenedAgent(key, openInboxAgent(hosts, key)) },
                emptyState =
                    when {
                        InboxEmptyState.Unavailable in emptyStates -> InboxEmptyState.Unavailable
                        InboxEmptyState.Checking in emptyStates -> InboxEmptyState.Checking
                        else -> InboxEmptyState.ConfirmedEmpty
                    },
                modifier = Modifier.weight(1f),
                onTogglePin = { key -> hosts[key.host]?.readyChat?.toggleInboxPin(key.agent) },
                onMarkRead = { key -> hosts[key.host]?.readyChat?.markInboxRead(key.agent) },
                query = query,
                onSearch = { query = it },
            )
        } else {
            TextButton(onClick = { opened = null }) { Text(stringResource(R.string.inbox_back)) }
            val chat = agent.chat
            val host = hosts[agent.key.host]
            if (host != null) Text(host.name, Modifier.padding(horizontal = 16.dp))
            if (chat != null && host?.readyChat === chat) {
                ChatRoute(chat, enableReconnect = true, agent = agent.key.agent)
            } else {
                Text(stringResource(R.string.inbox_agent_unavailable))
            }
        }
    }
}

private data class HostInboxSnapshot(
    val entries: List<InboxEntry<InboxAgentKey>>,
    val emptyState: InboxEmptyState,
)

@Composable
private fun InboxHost.inboxSnapshot(): HostInboxSnapshot {
    val chat = readyChat ?: return HostInboxSnapshot(emptyList(), InboxEmptyState.Unavailable)
    val view by chat.state.collectAsState()
    val rows =
        chat.inbox
            ?.rows
            ?.collectAsState()
            ?.value ?: liveInboxRows(view.sessions, view.inventoryFreshness, view.phases)
    return HostInboxSnapshot(entries(view, rows), inboxEmptyState(view.sessions, view.inventoryFreshness))
}
