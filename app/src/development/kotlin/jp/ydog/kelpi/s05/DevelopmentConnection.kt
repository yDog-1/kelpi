package jp.ydog.kelpi.s05

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.unit.dp
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.kelpi.OrdinaryConnectedScreen
import jp.ydog.kelpi.R
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.persistence.AppDraftOwners
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.HostProfileId
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.persistence.draftIoDispatcher
import jp.ydog.kelpi.session.CoreConnection
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.TerminalAttach
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.sdkTerminalAttach
import jp.ydog.kelpi.transport.HostTrustFailure
import jp.ydog.kelpi.transport.HostTrustState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
                    connection = Connection.Ready(sdkTerminalAttach(core), client, this, config.draftProfileId, host.trust)
                    awaitCancellation()
                }
            }
        } catch (_: HostTrustFailure) {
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
            Connection.Connecting -> {
                Text(if (fixture) "Connecting to S05 fixture" else "Connecting to development host")
            }

            is Connection.Failed -> {
                Text(current.message)
            }

            Connection.Disconnecting -> {
                Text("Disconnecting…")
            }

            Connection.Disconnected -> {
                Text("Disconnected")
            }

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
                val chat =
                    remember(current.client, current.draftProfileId) {
                        val drafts =
                            current.draftProfileId?.let { AppDraftOwners.get(context).forHost(it) }
                                ?: DraftController(InMemoryDraftPersistence(), current.scope, draftIoDispatcher)
                        ChatController(current.client, drafts, current.scope, current.trust)
                    }
                if (current.draftProfileId == null) Text(stringResource(R.string.draft_memory_only))
                Text(label)
                OrdinaryConnectedScreen(current.attach, chat, current.scope)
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
        val attach: TerminalAttach,
        val client: SessionClient,
        val scope: CoroutineScope,
        val draftProfileId: HostProfileId?,
        val trust: StateFlow<HostTrustState>,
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
    private val mutableTrust = MutableStateFlow(HostTrustState.Snapshot())
    internal val trust = mutableTrust.asStateFlow()

    private fun ssh(command: String) =
        SshExecConfig(
            host = host,
            port = port,
            user = user,
            credentials = credentials,
            hostKeys = SshHostKeyVerification(pinnedKeys),
            remoteCommand = listOf(command),
        )

    private suspend fun open(command: String): ByteStreamTransport {
        mutableTrust.value.trustFailure?.let { throw HostTrustFailure(it) }
        try {
            return SshExecTransport.open(ssh(command))
        } catch (failure: SshTransportException.HostKeyRejected) {
            val reason =
                when (failure.reason) {
                    SshTransportException.HostKeyRejected.Reason.CHANGED -> HostTrustFailure.Reason.CHANGED
                    SshTransportException.HostKeyRejected.Reason.UNKNOWN -> HostTrustFailure.Reason.UNKNOWN
                }
            mutableTrust.value = HostTrustState.Snapshot(reason)
            throw HostTrustFailure(reason)
        }
    }

    private val connection = CoreConnection(structuredTarget, { open("kelpi-s05-core") }, { open("kelpi-s05-pi") })

    suspend fun withCore(use: suspend (HerdrSession) -> Unit) = connection.withCore(use)

    suspend fun sessions(
        core: HerdrSession,
        scope: CoroutineScope,
    ): SessionClient = connection.sessions(core, scope)
}
