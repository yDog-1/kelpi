package jp.ydog.kelpi

import androidx.compose.runtime.Composable
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.session.TerminalAttach
import jp.ydog.kelpi.terminal.ConnectedChat
import kotlinx.coroutines.CoroutineScope

internal const val HAS_TERMINAL_RENDERER = true

@Composable
internal fun OrdinaryConnectedScreen(
    attach: TerminalAttach,
    chat: ChatController,
    ownerScope: CoroutineScope,
) {
    ConnectedChat(attach, chat, ownerScope)
}
