package jp.ydog.kelpi.chat

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.res.stringResource
import jp.ydog.kelpi.R
import jp.ydog.kelpi.session.ChatSessionKey

@Composable
internal fun ChatRoute(
    controller: ChatController,
    enableReconnect: Boolean = false,
    onTerminal: ((TerminalDestination) -> Unit)? = null,
    agent: ChatSessionKey? = null,
) {
    val state = controller.state.collectAsState().value
    val chat = state.option?.chat

    if (agent != null && chat?.key != agent) {
        val message =
            if (state.option?.unverifiedChatKey == agent) R.string.chat_binding_invalid else R.string.inbox_agent_unavailable
        Text(stringResource(message))
        return
    }

    fun selected() = controller.isSelection(state.selectionEpoch, state.selectedScope, state.option)
    ChatScreen(
        state = state,
        showBrowser = agent == null,
        enableReconnect = enableReconnect,
        onTerminal = onTerminal?.let { open -> { target -> if (selected()) open(TerminalDestination.Direct(target)) } },
        onPane = onTerminal?.let { open -> { route -> open(TerminalDestination.Pane(route)) } },
        onSelect = { group, option -> controller.select(group, option, state.selectionEpoch) },
        onScope = { previous, group -> controller.selectScope(previous, group, state.selectionEpoch) },
        onEdit = { text -> if (chat != null && selected()) controller.editDraft(chat, text) },
        onRetry = { if (chat != null && selected()) controller.retryDraft(chat) },
        onSend = { if (chat != null && selected()) controller.send(chat) },
        onReconnect = { if (chat != null && selected()) controller.reconnect(chat) },
        loadHistory =
            chat?.let { session ->
                { cursor, direction -> controller.history(state.selectionEpoch, session, cursor, direction) }
            },
    )
}
