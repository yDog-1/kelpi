package jp.ydog.kelpi.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import jp.ydog.kelpi.session.TerminalTarget

@Composable
internal fun ChatRoute(
    controller: ChatController,
    enableReconnect: Boolean = false,
    onTerminal: ((TerminalTarget) -> Unit)? = null,
) {
    val state = controller.state.collectAsState().value
    val chat = state.option?.chat

    fun selected() = controller.isSelection(state.selectionEpoch, state.selectedScope, state.option)
    ChatScreen(
        state = state,
        enableReconnect = enableReconnect,
        onTerminal = onTerminal?.let { open -> { target -> if (selected()) open(target) } },
        onSelect = { group, option -> controller.select(group, option, state.selectionEpoch) },
        onScope = { previous, group -> controller.selectScope(previous, group, state.selectionEpoch) },
        onEdit = { text -> if (chat != null && selected()) controller.editDraft(chat, text) },
        onRetry = { if (chat != null && selected()) controller.retryDraft(chat) },
        onSend = { if (chat != null && selected()) controller.send(chat) },
        onReconnect = { if (chat != null && selected()) controller.reconnect(chat) },
    )
}
