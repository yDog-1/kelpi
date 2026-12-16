package jp.ydog.kelpi

import androidx.compose.runtime.Composable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.terminal.ConnectedChat
import kotlinx.coroutines.CoroutineScope

internal const val HAS_TERMINAL_RENDERER = true

@Composable
internal fun OrdinaryConnectedScreen(
    core: HerdrSession,
    chat: ChatController,
    ownerScope: CoroutineScope,
) {
    ConnectedChat(core, chat, ownerScope)
}
