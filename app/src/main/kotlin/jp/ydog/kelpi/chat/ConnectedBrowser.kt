package jp.ydog.kelpi.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import jp.ydog.kelpi.R

@Composable
internal fun ConnectedBrowser(
    chat: ChatController,
    onInbox: () -> Unit,
    onTerminal: ((TerminalDestination) -> Unit)? = null,
) {
    var historyOpen by remember(chat) { mutableStateOf(false) }
    val history = chat.savedHistory
    Column(Modifier.fillMaxSize()) {
        if (historyOpen && history != null) {
            SavedHistoryScreen(history) { historyOpen = false }
        } else {
            TextButton(onClick = onInbox) { Text(stringResource(R.string.inbox_title)) }
            if (history != null) {
                TextButton(onClick = { historyOpen = true }) { Text(stringResource(R.string.history_open_saved)) }
            }
            ChatRoute(chat, enableReconnect = true, onTerminal = onTerminal)
        }
    }
}
