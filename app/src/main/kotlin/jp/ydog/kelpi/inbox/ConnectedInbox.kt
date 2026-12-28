package jp.ydog.kelpi.inbox

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import jp.ydog.kelpi.R
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.ChatRoute
import jp.ydog.kelpi.chat.SavedHistoryScreen
import jp.ydog.kelpi.chat.TerminalDestination
import jp.ydog.kelpi.session.ChatSessionKey

internal sealed interface InboxDestination {
    data object Browser : InboxDestination

    data object Inbox : InboxDestination

    data object Unavailable : InboxDestination

    data object SavedHistory : InboxDestination

    data class Agent(
        val key: ChatSessionKey,
    ) : InboxDestination
}

@Composable
internal fun ConnectedInbox(
    chat: ChatController,
    onTerminal: ((TerminalDestination) -> Unit)? = null,
    navigation: MutableState<InboxDestination> = remember(chat) { mutableStateOf<InboxDestination>(InboxDestination.Browser) },
) {
    var destination by navigation
    val state by chat.state.collectAsState()
    val current = destination
    BackHandler(enabled = current != InboxDestination.Browser && current != InboxDestination.SavedHistory) {
        destination =
            if (current is InboxDestination.Agent || current == InboxDestination.Unavailable) {
                InboxDestination.Inbox
            } else {
                InboxDestination.Browser
            }
    }
    Column(Modifier.fillMaxSize()) {
        when (current) {
            InboxDestination.Browser -> {
                TextButton(onClick = { destination = InboxDestination.Inbox }) { Text(stringResource(R.string.inbox_title)) }
                if (chat.savedHistory != null) {
                    TextButton(onClick = { destination = InboxDestination.SavedHistory }) {
                        Text(stringResource(R.string.history_open_saved))
                    }
                }
                ChatRoute(chat, enableReconnect = true, onTerminal = onTerminal)
            }

            InboxDestination.Inbox -> {
                TextButton(onClick = { destination = InboxDestination.Browser }) { Text(stringResource(R.string.inbox_browser)) }
                val tracker = chat.inbox
                val trackedRows = tracker?.rows?.collectAsState()?.value
                InboxScreen(
                    rows = trackedRows ?: liveInboxRows(state.sessions, state.inventoryFreshness, state.phases),
                    agentName = { it.terminal.id.value },
                    onOpen = { key ->
                        destination = if (chat.selectAgent(key)) InboxDestination.Agent(key) else InboxDestination.Unavailable
                    },
                    modifier = Modifier.weight(1f),
                    emptyState = inboxEmptyState(state.sessions, state.inventoryFreshness),
                    onTogglePin = tracker?.let { chat::toggleInboxPin },
                    onMarkRead = tracker?.let { chat::markInboxRead },
                )
            }

            InboxDestination.SavedHistory -> {
                val source = chat.savedHistory
                if (source != null) SavedHistoryScreen(source) { destination = InboxDestination.Browser }
            }

            InboxDestination.Unavailable -> {
                TextButton(onClick = { destination = InboxDestination.Inbox }) { Text(stringResource(R.string.inbox_back)) }
                Text(stringResource(R.string.inbox_agent_unavailable))
            }

            is InboxDestination.Agent -> {
                TextButton(onClick = { destination = InboxDestination.Inbox }) { Text(stringResource(R.string.inbox_back)) }
                ChatRoute(chat, enableReconnect = true, agent = current.key)
            }
        }
    }
}
