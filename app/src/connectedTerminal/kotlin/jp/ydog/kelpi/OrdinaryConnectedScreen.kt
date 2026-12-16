package jp.ydog.kelpi

import androidx.compose.runtime.Composable
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.terminal.ConnectedChat
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun OrdinaryConnectedScreen(
    core: HerdrSession,
    chat: ChatController,
    ownerScope: CoroutineScope,
) {
    ConnectedChat(core, chat, ownerScope)
}
