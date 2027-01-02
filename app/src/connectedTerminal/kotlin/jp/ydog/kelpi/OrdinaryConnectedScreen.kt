package jp.ydog.kelpi

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.session.TerminalAttach
import jp.ydog.kelpi.terminal.ConnectedChat
import jp.ydog.kelpi.terminal.TerminalComposerDialog
import jp.ydog.kelpi.terminal.TerminalComposerHost
import kotlinx.coroutines.CoroutineScope

internal const val HAS_TERMINAL_RENDERER = true

@Composable
internal fun OrdinaryConnectedScreen(
    attach: TerminalAttach,
    chat: ChatController,
    ownerScope: CoroutineScope,
    composerHost: TerminalComposerHost? = null,
    imageAuthorized: (() -> Boolean)? = null,
    onInbox: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val composer = composerHost ?: remember { TerminalComposerHost(scope) }
    ConnectedChat(attach, chat, ownerScope, composer::open, imageAuthorized, onInbox)
    if (composerHost == null) TerminalComposerDialog(composer)
}
