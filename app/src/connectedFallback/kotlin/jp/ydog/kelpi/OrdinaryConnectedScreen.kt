package jp.ydog.kelpi

import androidx.compose.runtime.Composable
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.ConnectedBrowser
import jp.ydog.kelpi.session.TerminalAttach
import jp.ydog.kelpi.terminal.TerminalComposerHost
import kotlinx.coroutines.CoroutineScope

internal const val HAS_TERMINAL_RENDERER = false

@Composable
internal fun OrdinaryConnectedScreen(
    attach: TerminalAttach,
    chat: ChatController,
    ownerScope: CoroutineScope,
    composerHost: TerminalComposerHost? = null,
    imageAuthorized: (() -> Boolean)? = null,
    onInbox: () -> Unit,
) {
    ConnectedBrowser(chat, onInbox)
}
