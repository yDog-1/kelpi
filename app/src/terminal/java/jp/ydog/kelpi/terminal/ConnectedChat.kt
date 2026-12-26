package jp.ydog.kelpi.terminal

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.TerminalDestination
import jp.ydog.kelpi.inbox.ConnectedInbox
import jp.ydog.kelpi.inbox.InboxDestination
import jp.ydog.kelpi.session.TerminalAttach
import kotlinx.coroutines.CoroutineScope

@Composable
internal fun ConnectedChat(
    attach: TerminalAttach,
    chat: ChatController,
    ownerScope: CoroutineScope,
    openComposer: (TerminalComposerTarget) -> Unit,
) {
    var target by remember(chat) { mutableStateOf<TerminalDestination?>(null) }
    val navigation = remember(chat) { mutableStateOf<InboxDestination>(InboxDestination.Browser) }
    val terminal = target
    if (terminal == null) {
        ConnectedInbox(chat, onTerminal = { target = it }, navigation = navigation)
    } else {
        var keyboard by remember(terminal) { mutableStateOf(false) }
        BackHandler { target = null }
        val destinationAttach = remember(attach, chat, terminal) { chat.terminalAttachFor(terminal, attach) }
        TerminalPane(
            destinationAttach,
            terminal.target,
            Modifier.fillMaxSize().semantics { contentDescription = "Terminal pane" },
            showKeyboard = keyboard,
            ownerScope = ownerScope,
            openComposer = openComposer,
            toolbar = { compose ->
                FlowRow(Modifier.fillMaxWidth()) {
                    Button(onClick = { target = null }) { Text("Back to chat") }
                    Button(onClick = { keyboard = !keyboard }) { Text("Keyboard") }
                    Button(onClick = { compose?.invoke() }, enabled = compose != null) { Text("Paste text") }
                }
                Text(terminal.target.id.value)
            },
        )
    }
}
