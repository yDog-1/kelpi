package jp.ydog.kelpi.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import jp.ydog.kelpi.session.TerminalTarget

@Composable
internal fun ChatRoute(
    controller: ChatController,
    enableReconnect: Boolean = false,
    onTerminal: ((TerminalTarget) -> Unit)? = null,
) {
    val state by controller.state.collectAsState()
    val chat = state.option?.chat
    ChatScreen(
        state = state,
        enableReconnect = enableReconnect,
        onTerminal = onTerminal,
        onSelect = controller::select,
        onEdit = { text -> if (chat != null) controller.editDraft(chat, text) },
        onRetry = { if (chat != null) controller.retryDraft(chat) },
        onSend = { if (chat != null) controller.send(chat) },
        onReconnect = { if (chat != null) controller.reconnect(chat) },
    )
}
