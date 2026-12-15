package jp.ydog.kelpi.s05

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.kelpi.chat.ChatScreen
import jp.ydog.kelpi.pi.PiSessionClient
import jp.ydog.kelpi.pi.discoverPiSession
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.terminal.TerminalPane
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Base64

class LiveFixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                var connection by remember { mutableStateOf<Connection>(Connection.Connecting) }
                LaunchedEffect(Unit) {
                    try {
                        val host = FixtureHost(intent, cacheDir.resolve("s05-client-key"))
                        host.withCore { core ->
                            val client =
                                checkNotNull(withTimeoutOrNull(15_000) { host.sessions(core, this@LaunchedEffect) })
                            connection = Connection.Ready(core, client)
                            awaitCancellation()
                        }
                    } catch (rejected: SshTransportException.HostKeyRejected) {
                        connection = Connection.Failed("Fixture host key rejected")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failed: Exception) {
                        connection = Connection.Failed("Fixture connection failed (${failed.javaClass.simpleName})")
                    }
                }
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
                    when (val current = connection) {
                        Connection.Connecting -> Text("Connecting to S05 fixture")
                        is Connection.Failed -> Text(current.message)
                        is Connection.Ready -> LiveFixture(current.core, current.client)
                    }
                }
            }
        }
    }
}

private sealed interface Connection {
    data object Connecting : Connection

    data class Failed(
        val message: String,
    ) : Connection

    data class Ready(
        val core: HerdrSession,
        val client: SessionClient,
    ) : Connection
}

private class FixtureHost(
    intent: Intent,
    key: File,
) {
    private val host = "127.0.0.1"
    private val port = intent.getIntExtra("port", 0).also { require(it in 1..65535) }
    private val user = requireNotNull(intent.getStringExtra("user")).also { require(it.matches(Regex("[a-zA-Z0-9_-]+"))) }
    private val pin = SshHostKey.fromBlob(Base64.getDecoder().decode(requireNotNull(intent.getStringExtra("hostKey"))))
    private val pinnedKeys = InMemorySshHostKeyStore().apply { record(host, port, pin) }
    private val credentials = SshCredentials.KeyFiles(listOf(key.toPath()))
    private val structuredTarget = intent.getStringExtra("structuredTerminal")?.let { TerminalTarget(TerminalId(it)) }

    private fun ssh(command: String) =
        SshExecConfig(
            host = host,
            port = port,
            user = user,
            credentials = credentials,
            hostKeys = SshHostKeyVerification(pinnedKeys),
            remoteCommand = listOf(command),
        )

    suspend fun withCore(use: suspend (HerdrSession) -> Unit) {
        val transport = SshExecTransport.open(ssh("kelpi-s05-core"))
        try {
            val core = checkNotNull(withTimeoutOrNull(10_000) { HerdrSession.connect(transport, framed = true) })
            try {
                use(core)
            } finally {
                withContext(NonCancellable) { core.close() }
            }
        } finally {
            transport.close()
        }
    }

    suspend fun sessions(
        core: HerdrSession,
        scope: CoroutineScope,
    ): SessionClient {
        val targets =
            TerminalListRpc
                .list(core)
                .terminals
                .filter { it.state == "live" }
                .map { TerminalTarget(TerminalId(it.address)) }
        val openBridge = suspend { SshExecTransport.open(ssh("kelpi-s05-pi")) }
        val live =
            structuredTarget?.takeIf { it in targets }?.let { target ->
                val details = TerminalGetRpc.get(core, target.id.value)
                val pid = (details.pid as? OptionalNullable.Value)?.value
                val identity =
                    try {
                        withTimeoutOrNull(5_000) { discoverPiSession(target, openBridge) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                identity?.takeIf { details.state == "live" && pid == it.process.pid.toUInt() }
            }
        val pi = live?.let { PiSessionClient(it, scope, openBridge) }
        return FixtureSessions(targets.map { target -> SessionOption(target, live?.takeIf { it.terminal == target }) }, pi)
    }
}

private class FixtureSessions(
    options: List<SessionOption>,
    private val pi: PiSessionClient?,
) : SessionClient {
    override val sessions = MutableStateFlow(options)
    override val currentRun = pi?.currentRun ?: MutableStateFlow<ChatRun?>(null)

    override suspend fun send(
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome = pi?.send(session, request, text) ?: SendOutcome.Stale

    override suspend fun reconnect() {
        pi?.reconnect()
    }
}

@Composable
private fun LiveFixture(
    core: HerdrSession,
    client: SessionClient,
) {
    val run by client.currentRun.collectAsState()
    var target by remember { mutableStateOf<TerminalTarget?>(null) }
    Text("S05 test fixture · one send")
    ChatScreen(client, visible = target == null, canSend = run == null, enableReconnect = true, onTerminal = { target = it })
    target?.let { terminal ->
        var keyboard by remember(terminal) { mutableStateOf(false) }
        BackHandler { target = null }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth()) {
                Button(onClick = { target = null }) { Text("Back to chat") }
                Button(onClick = { keyboard = !keyboard }) { Text("Keyboard") }
            }
            Text(terminal.id.value)
            TerminalPane(
                core,
                terminal,
                Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = "Terminal pane" },
                showKeyboard = keyboard,
            )
        }
    }
}
