package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.transport.HostTrustFailure
import jp.ydog.kelpi.transport.HostTrustState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Keep one instance per saved profile ID in a scope that outlives view recreation.
 * The opener must use the saved pin for every channel and report rejection as [HostTrustFailure].
 */
internal class ForegroundConnection(
    val profileId: UUID,
    private val lifetime: CoroutineScope,
    private val chatDispatcher: CoroutineDispatcher,
    private val drafts: () -> DraftController,
    private val connectionFactory: (suspend (Command) -> ByteStreamTransport) -> CoreConnection = ::savedHostCoreConnection,
    private val open: suspend (UUID, Command) -> ByteStreamTransport,
) {
    sealed interface Command {
        data object CORE : Command

        data class VerifyPiSocketPath(
            val pid: Int,
        ) : Command

        data class PiSocket(
            val path: String,
        ) : Command
    }

    sealed interface Phase {
        data object Disconnected : Phase

        data object Connecting : Phase

        data object Disconnecting : Phase

        data object Failed : Phase

        data object Closed : Phase

        data class Ready(
            val core: ConnectedCore,
            val client: SessionClient,
            val scope: CoroutineScope,
            val live: Live,
        ) : Phase
    }

    data class State(
        val phase: Phase = Phase.Disconnected,
        override val trustFailure: HostTrustFailure.Reason? = null,
    ) : HostTrustState

    enum class Status { DISCONNECTED, CONNECTING, READY, DISCONNECTING, FAILED, CLOSED }

    data class Summary(
        val status: Status,
        val trustFailure: HostTrustFailure.Reason?,
    )

    data class Access(
        val summary: Summary,
        val live: Live?,
    )

    /** Run renderer jobs in [ownerScope]. Revocation cancels them before a new lease is issued. */
    data class TerminalAccess(
        val attach: TerminalAttach,
        val ownerScope: CoroutineScope,
    )

    inner class Live(
        val chat: ChatController,
        private val core: ConnectedCore,
        connectionScope: CoroutineScope,
    ) {
        private val terminalJob = SupervisorJob(connectionScope.coroutineContext[Job])
        private val terminalScope = CoroutineScope(connectionScope.coroutineContext + terminalJob)
        private val lease =
            TerminalAccess(
                TerminalAttach { target, cols, rows ->
                    terminalJob.ensureActive()
                    core.terminal.open(target, cols, rows)
                },
                terminalScope,
            )

        val terminal: TerminalAccess?
            get() {
                val current = state.value
                val ready = current.phase as? Phase.Ready
                return lease.takeIf { ready?.live === this && current.trustFailure == null && !core.isClosed && terminalJob.isActive }
            }

        internal fun revokeTerminal() = terminalJob.cancel()

        internal suspend fun awaitTerminalRevoked() = terminalJob.join()
    }

    private val lock = Any()
    private val trustCheck = Mutex()
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    val access =
        state
            .map { current ->
                val status =
                    when (current.phase) {
                        Phase.Disconnected -> Status.DISCONNECTED
                        Phase.Connecting -> Status.CONNECTING
                        is Phase.Ready -> Status.READY
                        Phase.Disconnecting -> Status.DISCONNECTING
                        Phase.Failed -> Status.FAILED
                        Phase.Closed -> Status.CLOSED
                    }
                val live = (current.phase as? Phase.Ready)?.live?.takeIf { it.terminal != null }
                Access(Summary(status, current.trustFailure), live)
            }.distinctUntilChanged()
    val summary = access.map { it.summary }.distinctUntilChanged()
    private var connection: Job? = null

    /** Open using the saved profile. Never send a prompt or check an old run on connect. */
    fun connect() {
        val job =
            synchronized(lock) {
                if (connection != null || state.value.phase == Phase.Closed) return
                var failed = false
                lifetime
                    .launch(start = CoroutineStart.LAZY) {
                        try {
                            runConnection()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            failed = failure !is HostTrustFailure
                        }
                    }.also { job ->
                        connection = job
                        setPhase(Phase.Connecting)
                        job.invokeOnCompletion { cause ->
                            synchronized(lock) {
                                connection = null
                                if (state.value.phase != Phase.Closed) {
                                    setPhase(if (failed && cause == null) Phase.Failed else Phase.Disconnected)
                                }
                            }
                        }
                    }
            }
        job.start()
    }

    /** Recheck the original pin without replacing a live client or touching its unconfirmed run. */
    suspend fun retryTrust(): Boolean {
        val ready = state.value.phase as? Phase.Ready ?: return false
        return ready.scope
            .async {
                trustCheck.withLock {
                    if (state.value.trustFailure == null) return@withLock true
                    try {
                        openTransport(Command.CORE).close()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        return@withLock false
                    }
                    ready.live.awaitTerminalRevoked()
                    withContext(chatDispatcher) {
                        synchronized(lock) {
                            ensureActive()
                            if (state.value.phase !== ready || ready.core.isClosed) return@synchronized false
                            val live = Live(ready.live.chat, ready.core, ready.scope)
                            setState(State(ready.copy(live = live)))
                            true
                        }
                    }
                }
            }.await()
    }

    /** Call outside [Phase.Ready.scope] so its children can finish before this returns. */
    suspend fun disconnect() {
        val job =
            synchronized(lock) {
                if (connection != null && state.value.phase != Phase.Closed) setPhase(Phase.Disconnecting)
                connection
            }
        withContext(NonCancellable) { job?.cancelAndJoin() }
    }

    /** Shut admission before removal I/O starts. [close] subsequently cancels and joins the connection. */
    fun revoke() {
        synchronized(lock) { setState(State(Phase.Closed)) }
    }

    /** Revoke this instance before removing its profile. Like [disconnect], joins the connection. */
    suspend fun close() {
        revoke()
        disconnect()
    }

    private suspend fun runConnection() {
        connectionFactory(::openTransport).withCore { core ->
            coroutineScope {
                launch(start = CoroutineStart.UNDISPATCHED) { watchCoreClosure(core) }
                val client = checkNotNull(withTimeoutOrNull(15_000) { core.sessions(this@coroutineScope) })
                publishReady(core, client, this)
            }
        }
    }

    private suspend fun publishReady(
        core: ConnectedCore,
        client: SessionClient,
        scope: CoroutineScope,
    ) = withContext(chatDispatcher) {
        synchronized(lock) {
            ensureActive()
            if (state.value.phase != Phase.Connecting) throw CancellationException()
            check(!core.isClosed)
            val guarded = guarded(client, scope)
            val chat = ChatController(guarded, drafts(), CoroutineScope(scope.coroutineContext + chatDispatcher), state)
            setPhase(Phase.Ready(core, guarded, scope, Live(chat, core, scope)))
        }
    }

    private suspend fun watchCoreClosure(core: ConnectedCore) {
        try {
            core.awaitClosure()
        } catch (failure: CoreClosed) {
            synchronized(lock) {
                if (state.value.phase is Phase.Ready) setPhase(Phase.Disconnecting)
            }
            throw failure
        }
    }

    private fun guarded(
        client: SessionClient,
        scope: CoroutineScope,
    ): SessionClient =
        object : SessionClient by client {
            private fun checkReady() {
                scope.ensureActive()
                val ready = state.value.phase as? Phase.Ready
                if (ready?.scope !== scope || ready.core.isClosed) throw CancellationException()
                checkTrust()
            }

            override suspend fun send(
                session: LiveSession,
                request: RequestId,
                text: String,
            ): SendOutcome {
                checkReady()
                return client.send(session, request, text)
            }

            override suspend fun sendInSpace(
                spaceId: String,
                session: LiveSession,
                request: RequestId,
                text: String,
            ): SendOutcome {
                checkReady()
                return client.sendInSpace(spaceId, session, request, text)
            }

            override suspend fun reconnect(session: LiveSession) {
                checkReady()
                client.reconnect(session)
            }
        }

    private suspend fun openTransport(command: Command): ByteStreamTransport {
        val context = currentCoroutineContext()

        fun checkCanOpen() {
            context.ensureActive()
            when (state.value.phase) {
                Phase.Connecting, is Phase.Ready -> if (command != Command.CORE) checkTrust()
                else -> throw CancellationException()
            }
        }
        checkCanOpen()
        val transport =
            try {
                open(profileId, command)
            } catch (failure: HostTrustFailure) {
                synchronized(lock) {
                    if (state.value.phase != Phase.Closed) {
                        setState(state.value.copy(trustFailure = failure.reason))
                    }
                }
                throw failure
            }
        try {
            synchronized(lock) {
                checkCanOpen()
                if (command == Command.CORE && state.value.phase == Phase.Connecting) {
                    setState(state.value.copy(trustFailure = null))
                }
            }
            return transport
        } catch (failure: Exception) {
            transport.close()
            throw failure
        }
    }

    private fun checkTrust() {
        state.value.trustFailure?.let { throw HostTrustFailure(it) }
    }

    private fun setPhase(phase: Phase) = setState(state.value.copy(phase = phase))

    private fun setState(next: State) {
        val previousLive = (state.value.phase as? Phase.Ready)?.live
        mutableState.value = next
        if (next.trustFailure != null || (next.phase as? Phase.Ready)?.live !== previousLive) previousLive?.revokeTerminal()
    }
}
