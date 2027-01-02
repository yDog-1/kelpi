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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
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
    val imageDestination: TerminalImageTarget?,
    val imageOffer: TerminalImageOffer? = null,
    val send: suspend (String) -> TerminalPasteResult,
) {
    constructor(available: () -> Boolean, send: suspend (String) -> TerminalPasteResult) : this(available, null, null, send)
}

internal class TerminalImageOffer(
    val current: () -> Boolean,
    val validity: Flow<Boolean>,
    val discover: suspend () -> TerminalImageTarget?,
)

internal class TerminalComposerHost(
    private val scope: CoroutineScope,
) {
    var target by mutableStateOf<TerminalComposerTarget?>(null)
        private set
    var draft by mutableStateOf("")
        private set
    private var state by mutableStateOf<ComposerState>(ComposerState.Ready)
    val images = TerminalComposerImages(scope)
    private var imageDiscovery: Job? = null
    private var imageCapability by mutableStateOf<ImageCapability?>(null)
    private var imageWatch: Job? = null
    val imageCapabilityMessage: String?
        get() =
            when (imageCapability) {
                ImageCapability.Checking -> "Checking whether this Pi accepts images…"
                ImageCapability.Unavailable -> "Image input is unavailable for this Pi."
                null -> null
            }
    val sending get() = state == ComposerState.Sending || images.sending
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
        if (this.target != null) return
        this.target = target
        target.imageDestination?.let { images.open(it, target.available) }
        val offer = target.imageOffer ?: return

        fun current() = target.available() && offer.current()
        if (!current()) return
        imageCapability = ImageCapability.Checking
        imageWatch =
            scope.launch {
                merge(snapshotFlow { current() }, offer.validity).first { !it }
                imageDiscovery?.cancel()
                if (imageCapability == ImageCapability.Checking) imageCapability = ImageCapability.Unavailable
                images.invalidate()
            }
        imageDiscovery =
            scope.launch {
                val destination =
                    try {
                        offer.discover()
                    } catch (_: CancellationException) {
                        ensureActive()
                        null
                    } catch (_: Exception) {
                        null
                    }
                if (this@TerminalComposerHost.target === target && imageCapability == ImageCapability.Checking) {
                    if (destination != null && current()) {
                        images.open(destination, ::current, fixture = false)
                        imageCapability = null
                    } else {
                        imageCapability = ImageCapability.Unavailable
                    }
                }
            }
    }

    fun close() {
        if (sending) return
        imageWatch?.cancel()
        imageDiscovery?.cancel()
        images.close()
        imageCapability = null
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
        if (sending || uncertain || images.blocksPaste || draft.isEmpty() || !destination.available()) return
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
internal fun TerminalComposerDialog(
    host: TerminalComposerHost,
    extraControls: (@Composable () -> Unit)? = null,
) {
    val target = host.target ?: return
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false),
    ) {
        Surface {
            TerminalComposer(host, available = target.available(), extraControls = extraControls)
        }
    }
}

@Composable
private fun TerminalComposer(
    host: TerminalComposerHost,
    available: Boolean,
    extraControls: (@Composable () -> Unit)?,
) {
    Column(
        modifier = Modifier.fillMaxSize().imePadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        extraControls?.invoke()
        val images = host.images
        val imageMode = images.showCaption
        Text(if (imageMode) "Send image to Pi" else "Paste into terminal")
        images.session?.let { session ->
            key(session.serial) {
                TerminalComposerImagePicker(session, enabled = available && !host.sending && !host.uncertain)
            }
        }
        key(imageMode) {
            OutlinedTextField(
                value = if (imageMode) images.caption else host.draft,
                onValueChange = if (imageMode) images::editCaption else host::edit,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                enabled = !host.sending && (!imageMode || images.editable),
                label = { Text(if (imageMode) "Caption (optional)" else "Text") },
                singleLine = false,
            )
        }
        images.message?.let { Text(it) }
        host.imageCapabilityMessage?.let { Text(it) }
        if (!imageMode) host.message?.let { Text(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = host::close, enabled = !host.sending) { Text("Cancel") }
            if (imageMode) {
                Button(
                    enabled = available && images.canSend && !host.sending && !host.uncertain,
                    onClick = images::send,
                ) { Text("Send image") }
            } else {
                Button(
                    enabled = available && host.draft.isNotEmpty() && !host.sending && !host.uncertain && !images.blocksPaste,
                    onClick = host::send,
                ) { Text("Paste") }
            }
        }
    }
}

private enum class ImageCapability { Checking, Unavailable }

private sealed interface ComposerState {
    data object Ready : ComposerState

    data object Sending : ComposerState

    data object DeliveryUnknown : ComposerState

    data class Failed(
        val message: String,
    ) : ComposerState
}
