package jp.ydog.kelpi

import androidx.compose.runtime.Composable
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.ChatRoute
import jp.ydog.kelpi.session.TerminalAttach
import kotlinx.coroutines.CoroutineScope

internal const val HAS_TERMINAL_RENDERER = false

@Composable
internal fun OrdinaryConnectedScreen(
    attach: TerminalAttach,
    chat: ChatController,
    ownerScope: CoroutineScope,
) {
    ChatRoute(chat, enableReconnect = true)
}
