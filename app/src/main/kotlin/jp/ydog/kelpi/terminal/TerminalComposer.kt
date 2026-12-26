package jp.ydog.kelpi.terminal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal enum class TerminalPasteResult {
    Sent,
    MultilineUnsupported,
    InvalidText,
    NotSent,
    DeliveryUnknown,
}

internal class TerminalComposerTarget(
    val available: () -> Boolean,
    val send: suspend (String) -> TerminalPasteResult,
)

internal class TerminalComposerHost(
    private val scope: CoroutineScope,
) {
    var target by mutableStateOf<TerminalComposerTarget?>(null)
        private set
    var draft by mutableStateOf("")
        private set
    private var state by mutableStateOf<ComposerState>(ComposerState.Ready)
    val sending get() = state == ComposerState.Sending
    val uncertain get() = state == ComposerState.DeliveryUnknown
    val message: String?
        get() =
            when (val current = state) {
                is ComposerState.Failed -> {
                    current.message
                }

                ComposerState.DeliveryUnknown -> {
                    "Delivery could not be confirmed. Check the terminal before trying again; this paste cannot be resent here."
                }

                ComposerState.Sending -> {
                    "Pasting…"
                }

                ComposerState.Ready -> {
                    if (target?.available() == false) "Terminal is unavailable. Your text has not been sent." else null
                }
            }

    fun open(target: TerminalComposerTarget) {
        if (this.target == null) this.target = target
    }

    fun close() {
        if (sending) return
        target = null
        draft = ""
        state = ComposerState.Ready
    }

    fun edit(text: String) {
        if (sending) return
        draft = text
        if (state is ComposerState.Failed) state = ComposerState.Ready
    }

    fun send() {
        val destination = target ?: return
        if (sending || uncertain || draft.isEmpty() || !destination.available()) return
        val text = draft
        state = ComposerState.Sending
        scope.launch {
            when (destination.send(text)) {
                TerminalPasteResult.Sent -> {
                    state = ComposerState.Ready
                    close()
                }

                TerminalPasteResult.MultilineUnsupported -> {
                    state =
                        ComposerState.Failed("This terminal does not support multiline paste. Your text was not sent.")
                }

                TerminalPasteResult.InvalidText -> {
                    state =
                        ComposerState.Failed("This text cannot be pasted into the terminal. Edit it and try again.")
                }

                TerminalPasteResult.NotSent -> {
                    state =
                        ComposerState.Failed("Text was not sent. Check the terminal connection and try again.")
                }

                TerminalPasteResult.DeliveryUnknown -> {
                    state = ComposerState.DeliveryUnknown
                }
            }
        }
    }
}

@Composable
internal fun TerminalComposerDialog(host: TerminalComposerHost) {
    val target = host.target ?: return
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false),
    ) {
        Surface {
            TerminalComposer(host, available = target.available())
        }
    }
}

@Composable
private fun TerminalComposer(
    host: TerminalComposerHost,
    available: Boolean,
) {
    Column(
        modifier = Modifier.fillMaxSize().imePadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Paste into terminal")
        OutlinedTextField(
            value = host.draft,
            onValueChange = host::edit,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            enabled = !host.sending,
            label = { Text("Text") },
            singleLine = false,
        )
        host.message?.let { Text(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = host::close, enabled = !host.sending) { Text("Cancel") }
            Button(
                enabled = available && host.draft.isNotEmpty() && !host.sending && !host.uncertain,
                onClick = host::send,
            ) { Text("Paste") }
        }
    }
}

private sealed interface ComposerState {
    data object Ready : ComposerState

    data object Sending : ComposerState

    data object DeliveryUnknown : ComposerState

    data class Failed(
        val message: String,
    ) : ComposerState
}
