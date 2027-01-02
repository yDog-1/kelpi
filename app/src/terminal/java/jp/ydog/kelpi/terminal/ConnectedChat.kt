package jp.ydog.kelpi.terminal

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.ConnectedBrowser
import jp.ydog.kelpi.chat.TerminalDestination
import jp.ydog.kelpi.session.TerminalAttach
import kotlinx.coroutines.CoroutineScope

private const val SHORTCUT_PREFERENCES = "terminal_shortcuts"
private const val SHORTCUT_LAYOUT = "layout"

@Composable
internal fun ConnectedChat(
    attach: TerminalAttach,
    chat: ChatController,
    ownerScope: CoroutineScope,
    openComposer: (TerminalComposerTarget) -> Unit,
    imageAuthorized: (() -> Boolean)?,
    onInbox: () -> Unit,
) {
    var target by remember(chat) { mutableStateOf<TerminalDestination?>(null) }
    val terminal = target
    if (terminal == null) {
        ConnectedBrowser(chat, onInbox, onTerminal = { target = it })
    } else {
        BackHandler { target = null }
        val destinationAttach = remember(attach, chat, terminal) { chat.terminalAttachFor(terminal, attach) }
        val openImage = {
            if (imageAuthorized?.invoke() != true) {
                null
            } else {
                chat.terminalImageOffer(terminal)?.let { offer ->
                    TerminalImageOffer({ imageAuthorized() && offer.current() }, offer.validity, offer.discover)
                }
            }
        }
        TerminalScreen(destinationAttach, terminal, ownerScope, openComposer, openImage, onBack = { target = null })
    }
}

@Composable
private fun TerminalScreen(
    attach: TerminalAttach,
    terminal: TerminalDestination,
    ownerScope: CoroutineScope,
    openComposer: (TerminalComposerTarget) -> Unit,
    imageOffer: () -> TerminalImageOffer?,
    onBack: () -> Unit,
) {
    var keyboard by remember(terminal) { mutableStateOf(false) }
    var editing by remember(terminal) { mutableStateOf(false) }
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { context.getSharedPreferences(SHORTCUT_PREFERENCES, Context.MODE_PRIVATE) }
    var shortcuts by remember(preferences) {
        mutableStateOf(TerminalShortcutLayout.decode(preferences.getString(SHORTCUT_LAYOUT, null)))
    }
    Box(Modifier.fillMaxSize()) {
        val paneSemantics =
            if (editing) {
                Modifier.clearAndSetSemantics { hideFromAccessibility() }
            } else {
                Modifier.semantics { contentDescription = "Terminal pane" }
            }
        TerminalPane(
            attach,
            terminal.target,
            Modifier.fillMaxSize().then(paneSemantics),
            showKeyboard = keyboard,
            ownerScope = ownerScope,
            openComposer = openComposer,
            imageOffer = imageOffer,
            toolbar = { compose, sendShortcut ->
                FlowRow(Modifier.fillMaxWidth()) {
                    Button(onClick = onBack) { Text("Back to chat") }
                    Button(onClick = { keyboard = !keyboard }) { Text("Keyboard") }
                    Button(onClick = { compose?.invoke() }, enabled = compose != null) { Text("Paste text") }
                }
                Text(terminal.target.id.value)
                TerminalShortcutRow(shortcuts, if (editing) null else sendShortcut, onEdit = { editing = true })
            },
        )
        if (editing) {
            // Use an in-window overlay rather than swapping out the renderer or opening a new IME window.
            TerminalShortcutEditor(
                shortcuts,
                onChange = { layout ->
                    preferences.edit().putString(SHORTCUT_LAYOUT, layout.encode()).apply()
                    shortcuts = layout
                },
                onDone = { editing = false },
            )
        }
    }
}
