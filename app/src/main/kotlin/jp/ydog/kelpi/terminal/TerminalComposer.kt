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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineStart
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

internal class TerminalComposerHost {
    var target by mutableStateOf<TerminalComposerTarget?>(null)
        private set

    fun open(target: TerminalComposerTarget) {
        if (this.target == null) this.target = target
    }

    fun close() {
        target = null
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
            TerminalComposer(onDismiss = host::close, send = target.send, available = target.available())
        }
    }
}

@Composable
private fun TerminalComposer(
    onDismiss: () -> Unit,
    send: suspend (String) -> TerminalPasteResult,
    available: Boolean,
) {
    var draft by remember { mutableStateOf("") }
    var state by remember { mutableStateOf<ComposerState>(ComposerState.Ready) }
    val scope = rememberCoroutineScope()
    val sending = state == ComposerState.Sending
    val uncertain = state == ComposerState.DeliveryUnknown

    Column(
        modifier = Modifier.fillMaxSize().imePadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Paste into terminal")
        OutlinedTextField(
            value = draft,
            onValueChange = {
                draft = it
                if (state is ComposerState.Failed) state = ComposerState.Ready
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            enabled = !sending,
            label = { Text("Text") },
            singleLine = false,
        )
        when (val current = state) {
            is ComposerState.Failed -> {
                Text(current.message)
            }

            ComposerState.DeliveryUnknown -> {
                Text("Delivery could not be confirmed. Check the terminal before trying again; this paste cannot be resent here.")
            }

            ComposerState.Sending -> {
                Text("Pasting…")
            }

            ComposerState.Ready -> {
                if (!available) Text("Terminal is unavailable. Your text has not been sent.")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onDismiss, enabled = !sending) { Text("Cancel") }
            Button(
                enabled = available && draft.isNotEmpty() && !sending && !uncertain,
                onClick = {
                    val text = draft
                    state = ComposerState.Sending
                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        when (send(text)) {
                            TerminalPasteResult.Sent -> {
                                onDismiss()
                            }

                            TerminalPasteResult.MultilineUnsupported -> {
                                state = ComposerState.Failed("This terminal does not support multiline paste. Your text was not sent.")
                            }

                            TerminalPasteResult.InvalidText -> {
                                state = ComposerState.Failed("This text cannot be pasted into the terminal. Edit it and try again.")
                            }

                            TerminalPasteResult.NotSent -> {
                                state = ComposerState.Failed("Text was not sent. Check the terminal connection and try again.")
                            }

                            TerminalPasteResult.DeliveryUnknown -> {
                                state = ComposerState.DeliveryUnknown
                            }
                        }
                    }
                },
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
