package jp.ydog.kelpi.s05

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.kelpi.R
import jp.ydog.kelpi.chat.ChatScreen
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.DraftKey
import jp.ydog.kelpi.persistence.DraftPersistence
import jp.ydog.kelpi.persistence.DraftStore
import jp.ydog.kelpi.persistence.HostProfileId
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.persistence.draftIoDispatcher
import jp.ydog.kelpi.session.CoreConnection
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.terminal.TerminalPane
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Base64

@Composable
fun DevelopmentConnection(
    label: String,
    fixture: Boolean,
    loadConfig: () -> HostConfig,
) {
    var connection by remember { mutableStateOf<Connection>(Connection.Connecting) }
    var connectionJob by remember { mutableStateOf<Job?>(null) }
    val uiScope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    LaunchedEffect(Unit) {
        connectionJob = currentCoroutineContext()[Job]
        try {
            val config = loadConfig()
            val host = FixtureHost(config)
            host.withCore { core ->
                coroutineScope {
                    val client = checkNotNull(withTimeoutOrNull(15_000) { host.sessions(core, this@coroutineScope) })
                    connection = Connection.Ready(core, client, this, config.draftProfileId)
                    awaitCancellation()
                }
            }
        } catch (rejected: SshTransportException.HostKeyRejected) {
            connection = Connection.Failed(if (fixture) "Fixture host key rejected" else "Host key rejected")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            val prefix = if (fixture) "Fixture" else "Development"
            connection = Connection.Failed("$prefix connection failed (${failed.javaClass.simpleName})")
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
        when (val current = connection) {
            Connection.Connecting -> Text(if (fixture) "Connecting to S05 fixture" else "Connecting to development host")
            is Connection.Failed -> Text(current.message)
            Connection.Disconnecting -> Text("Disconnecting…")
            Connection.Disconnected -> Text("Disconnected")
            is Connection.Ready -> {
                if (!fixture) {
                    Button(onClick = {
                        connection = Connection.Disconnecting
                        uiScope.launch {
                            connectionJob?.cancelAndJoin()
                            connection = Connection.Disconnected
                        }
                    }) { Text("Disconnect") }
                }
                val controller =
                    remember(current.client, current.draftProfileId) {
                        val persistence =
                            current.draftProfileId?.let { host ->
                                object : DraftPersistence {
                                    override fun read(session: PiSessionId): String? =
                                        DraftStore(context).use { it.draft(DraftKey(host, session)) }

                                    override fun write(
                                        session: PiSessionId,
                                        text: String,
                                    ) = DraftStore(context).use { it.saveDraft(DraftKey(host, session), text) }

                                    override fun clear(session: PiSessionId) =
                                        DraftStore(context).use { it.clearDraft(DraftKey(host, session)) }
                                }
                            } ?: InMemoryDraftPersistence()
                        DraftController(persistence, uiScope, draftIoDispatcher)
                    }
                if (current.draftProfileId == null) Text(stringResource(R.string.draft_memory_only))
                LiveFixture(current.core, current.client, label, current.scope, controller)
            }
        }
    }
}

private sealed interface Connection {
    data object Connecting : Connection

    data object Disconnecting : Connection

    data object Disconnected : Connection

    data class Failed(
        val message: String,
    ) : Connection

    data class Ready(
        val core: HerdrSession,
        val client: SessionClient,
        val scope: CoroutineScope,
        val draftProfileId: HostProfileId?,
    ) : Connection
}

data class HostConfig(
    val host: String,
    val port: Int,
    val user: String,
    val hostKey: String,
    val structuredTerminal: String?,
    val key: File,
    val draftProfileId: HostProfileId? = null,
)

class FixtureHost(
    config: HostConfig,
) {
    private val host = config.host.also { require(it.isNotBlank()) }
    private val port = config.port.also { require(it in 1..65535) }
    private val user = config.user.also { require(it.matches(Regex("[a-zA-Z0-9_-]+"))) }
    private val pin = SshHostKey.fromBlob(Base64.getDecoder().decode(config.hostKey))
    private val pinnedKeys = InMemorySshHostKeyStore().apply { record(host, port, pin) }
    private val credentials = SshCredentials.KeyFiles(listOf(config.key.toPath()))
    private val structuredTarget = config.structuredTerminal?.let { TerminalTarget(TerminalId(it)) }

    private fun ssh(command: String) =
        SshExecConfig(
            host = host,
            port = port,
            user = user,
            credentials = credentials,
            hostKeys = SshHostKeyVerification(pinnedKeys),
            remoteCommand = listOf(command),
        )

    private val connection =
        CoreConnection(
            structuredTarget,
            { SshExecTransport.open(ssh("kelpi-s05-core")) },
            { SshExecTransport.open(ssh("kelpi-s05-pi")) },
        )

    suspend fun withCore(use: suspend (HerdrSession) -> Unit) = connection.withCore(use)

    suspend fun sessions(
        core: HerdrSession,
        scope: CoroutineScope,
    ): SessionClient = connection.sessions(core, scope)
}

@Composable
fun LiveFixture(
    core: HerdrSession,
    client: SessionClient,
    label: String = "S05 test fixture · one send",
    ownerScope: CoroutineScope? = null,
    draftController: DraftController? = null,
) {
    var target by remember { mutableStateOf<TerminalTarget?>(null) }
    Text(label)
    ChatScreen(client, visible = target == null, canSend = true, enableReconnect = true, draftController = draftController, onTerminal = {
        target =
            it
    })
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
                ownerScope = ownerScope,
            )
        }
    }
}
