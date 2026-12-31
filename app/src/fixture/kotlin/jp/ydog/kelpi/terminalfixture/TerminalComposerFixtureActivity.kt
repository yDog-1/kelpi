package jp.ydog.kelpi.terminalfixture

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import jp.ydog.kelpi.pi.ImageFixtureClient
import jp.ydog.kelpi.terminal.TerminalComposerDialog
import jp.ydog.kelpi.terminal.TerminalComposerHost
import jp.ydog.kelpi.terminal.TerminalComposerTarget
import jp.ydog.kelpi.terminal.TerminalPasteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class TerminalComposerFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val model = ViewModelProvider(this)[FixtureModel::class.java]
        setContent {
            MaterialTheme {
                Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
                    FixtureControls(model)
                    Button(enabled = model.connected && !model.discovering, onClick = model::openComposer) {
                        Text("Open composer")
                    }
                }
                TerminalComposerDialog(model.composer) { FixtureControls(model) }
            }
        }
    }

    class FixtureModel : ViewModel() {
        internal val composer = TerminalComposerHost(viewModelScope)
        internal var target by mutableStateOf(FixtureTarget.A)
            private set
        var connected by mutableStateOf(true)
            private set
        var discovering by mutableStateOf(false)
            private set
        var status by mutableStateOf<String?>(null)
            private set
        var textSink by mutableStateOf("(empty)")
            private set
        private var generation by mutableStateOf(0L)
        private var discovery: Job? = null

        internal fun select(target: FixtureTarget) {
            if (this.target == target) return
            invalidate()
            this.target = target
        }

        fun toggleConnection() {
            invalidate()
            connected = !connected
        }

        private fun invalidate() {
            composer.images.invalidate()
            generation++
            discovery?.cancel()
            discovering = false
            status = null
        }

        fun openComposer() {
            if (!connected || discovering || composer.target != null) return
            val original = target
            val lease = generation

            fun available() = connected && generation == lease
            discovering = true
            status = null
            discovery =
                viewModelScope.launch {
                    val images =
                        try {
                            ImageFixtureClient(original.port, original.terminal).discover()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    if (!available()) return@launch
                    discovering = false
                    status = if (images == null) "Image sending unavailable" else "Image sending available"
                    composer.open(
                        TerminalComposerTarget(::available, images) { text ->
                            if (!available()) {
                                TerminalPasteResult.NotSent
                            } else {
                                textSink = "${original.label}: $text"
                                TerminalPasteResult.Sent
                            }
                        },
                    )
                }
        }
    }
}

internal enum class FixtureTarget(
    val label: String,
    val port: Int,
    val terminal: String,
) {
    A("A", 18176, "image-a"),
    B("B", 18177, "image-b"),
    Unsupported("Unsupported", 18178, "unsupported"),
    LostReply("Lost reply", 18179, "lost-reply"),
}

@Composable
private fun FixtureControls(model: TerminalComposerFixtureActivity.FixtureModel) {
    Text("Target: ${model.target.label}")
    Row {
        FixtureTarget.entries.forEach { target ->
            TextButton(onClick = { model.select(target) }, enabled = target != model.target) { Text(target.label) }
        }
    }
    TextButton(onClick = model::toggleConnection) { Text(if (model.connected) "Disconnect" else "Reconnect") }
    if (model.discovering) Text("Discovering target…")
    model.status?.let { Text(it) }
    Text("Text sink: ${model.textSink}")
}
