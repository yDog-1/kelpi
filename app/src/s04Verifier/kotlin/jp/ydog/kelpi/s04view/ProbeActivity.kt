package jp.ydog.kelpi.s04view

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.kelpi.session.TerminalAttach
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.sdkTerminalAttach
import jp.ydog.kelpi.terminal.Grid
import jp.ydog.kelpi.terminal.PaneAttachment
import jp.ydog.kelpi.terminal.TerminalPane
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import java.util.Base64

class ProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                var session by remember { mutableStateOf<TerminalAttach?>(null) }
                var target by remember { mutableStateOf<TerminalTarget?>(null) }
                var problem by remember { mutableStateOf<String?>(null) }
                var attached by remember { mutableStateOf(false) }
                var compact by remember { mutableStateOf(false) }
                var keyboard by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    verifyPaneThreadOwnership()
                    try {
                        val host = "127.0.0.1"
                        val port = required("port").toInt()
                        val user = required("user")
                        val pin = SshHostKey.fromBlob(Base64.getDecoder().decode(required("hostKey")))
                        val store = InMemorySshHostKeyStore().apply { record(host, port, pin) }
                        target = TerminalTarget(TerminalId(required("terminal")))
                        val transport =
                            SshExecTransport.open(
                                SshExecConfig(
                                    host = host,
                                    port = port,
                                    user = user,
                                    credentials = SshCredentials.KeyFiles(listOf(filesDir.resolve("client_key").toPath())),
                                    hostKeys = SshHostKeyVerification(store),
                                    remoteCommand = listOf("fixture-only"),
                                ),
                            )
                        try {
                            val connected = HerdrSession.connect(transport, framed = true)
                            try {
                                session = sdkTerminalAttach(connected)
                                awaitCancellation()
                            } finally {
                                withContext(NonCancellable) { connected.close() }
                            }
                        } finally {
                            withContext(NonCancellable) { transport.close() }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failed: Exception) {
                        problem = failed.toString()
                    }
                }
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(6.dp)) {
                    val connected = session
                    val selected = target
                    if (connected == null || selected == null) {
                        Text(problem ?: "Connecting to fixture")
                    } else {
                        Row(Modifier.fillMaxWidth()) {
                            Button(onClick = { attached = !attached }) { Text(if (attached) "Detach" else "Attach") }
                            Button(onClick = { compact = !compact }, enabled = attached) {
                                Text(if (compact) "Expand" else "Compact")
                            }
                            Button(onClick = { keyboard = !keyboard }, enabled = attached) { Text("Keyboard") }
                        }
                        if (attached) {
                            TerminalPane(
                                connected,
                                selected,
                                (if (compact) Modifier.width(220.dp) else Modifier.fillMaxWidth())
                                    .weight(1f)
                                    .semantics { contentDescription = "Terminal pane" },
                                showKeyboard = keyboard,
                            )
                        } else {
                            Text("Detached")
                        }
                    }
                }
            }
        }
    }

    private fun required(name: String): String = requireNotNull(intent.getStringExtra(name)) { "Missing $name" }
}

private suspend fun verifyPaneThreadOwnership() {
    val grid = Grid(20u, 10u)
    val pane = PaneAttachment(grid)
    try {
        withContext(Dispatchers.Default) {
            check(runCatching { PaneAttachment(grid) }.exceptionOrNull() is IllegalStateException)
            check(runCatching { pane.output(byteArrayOf(65)) }.exceptionOrNull() is IllegalStateException)
            check(runCatching { pane.remoteResize(21u, 11u) }.exceptionOrNull() is IllegalStateException)
            check(runCatching { pane.resizeViewport(Grid(22u, 12u)) }.exceptionOrNull() is IllegalStateException)
            check(runCatching { pane.dispose() }.exceptionOrNull() is IllegalStateException)
        }
        check(pane.renderGrid == grid)
        pane.remoteResize(21u, 11u)
        check(pane.renderGrid == Grid(21u, 11u))
    } finally {
        pane.dispose()
    }
    pane.output(byteArrayOf(65))
    pane.remoteResize(30u, 15u)
    pane.dispose()
    check(pane.renderGrid == Grid(21u, 11u))
    Log.i("S04Verifier", "PASS Android main-thread ownership and disposed renderer")
}
