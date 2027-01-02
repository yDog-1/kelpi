package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.ChatRecovery
import jp.ydog.kelpi.history.HistoryCursor
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.hoststorage.SavedHostOpenException
import jp.ydog.kelpi.inbox.InboxMetadata
import jp.ydog.kelpi.inbox.InboxTracker
import jp.ydog.kelpi.inbox.MemoryInboxMetadata
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.terminal.TerminalImage
import jp.ydog.kelpi.terminal.TerminalImageResult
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
import kotlinx.coroutines.delay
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
import java.util.logging.Logger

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
    private val retryWait: suspend (Long) -> Unit = { delay(it) },
    private val inboxMetadata: InboxMetadata = MemoryInboxMetadata(),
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

        data class SavedHistory(
            val root: SavedHistoryRoot,
            val file: SavedHistoryFile?,
        ) : Command

        sealed interface Continuation : Command {
            val attempt: UUID

            class Stage(
                override val attempt: UUID,
                val size: Int,
            ) : Continuation

            class Cleanup(
                override val attempt: UUID,
                val identity: StagedArtifactIdentity,
            ) : Continuation
        }
    }

    sealed interface Phase {
        data object Disconnected : Phase

        data object Connecting : Phase

        data object Reconnecting : Phase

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

    enum class Status { DISCONNECTED, CONNECTING, RECONNECTING, READY, DISCONNECTING, FAILED, CLOSED }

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
        internal val savedHistory: SavedPiHistory,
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
                        Phase.Reconnecting -> Status.RECONNECTING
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
                            runConnections()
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
                            val live = Live(ready.live.chat, ready.live.savedHistory, ready.core, ready.scope)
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
        if (job != null) log.info("SSH stop requested by connection owner")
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

    private suspend fun runConnections() {
        val recovery = ChatRecovery()
        var attempt = 0
        var retries = 0
        while (true) {
            attempt++
            val starting = state.value.phase
            currentCoroutineContext().ensureActive()
            if (starting != Phase.Connecting && starting != Phase.Reconnecting) throw CancellationException()
            log.info("SSH attempt=$attempt starting phase=$starting")
            try {
                connectionFactory(::openTransport).withCore { core ->
                    coroutineScope {
                        launch(start = CoroutineStart.UNDISPATCHED) { watchCore(attempt) { core.awaitClosure() } }
                        val client =
                            withTimeoutOrNull(15_000) { core.sessions(this@coroutineScope, recovery.turns) }
                                ?: throw CoreSessionsTimedOut()
                        if (!publishReady(core, client, this, starting, recovery)) return@coroutineScope
                        retries = 0
                        log.info("SSH attempt=$attempt ready")
                        launch { watchCore(attempt) { core.monitorLiveness() } }
                    }
                }
                return
            } catch (cancelled: CancellationException) {
                log.info("SSH attempt=$attempt cancelled")
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                val reason = classify(failure)
                val retry =
                    synchronized(lock) {
                        val current = state.value
                        val eligible = current.phase == Phase.Reconnecting || current.phase is Phase.Ready
                        (eligible && reason.retryable && current.trustFailure == null && retries < RETRY_DELAYS.size)
                            .also { if (it) setPhase(Phase.Reconnecting) }
                    }
                log.info("SSH attempt=$attempt failed reason=${reason.label} retry=$retry")
                if (!retry) throw failure
                retryWait(RETRY_DELAYS[retries++])
            }
        }
    }

    private suspend fun publishReady(
        core: ConnectedCore,
        client: SessionClient,
        scope: CoroutineScope,
        starting: Phase,
        recovery: ChatRecovery,
    ): Boolean =
        withContext(chatDispatcher) {
            synchronized(lock) {
                ensureActive()
                if (state.value.phase != starting) throw CancellationException()
                if (core.isClosed) return@synchronized false
                val guarded = guarded(client, scope)
                val history =
                    SavedPiHistory(
                        profileId,
                        checkConnection = { checkReady(scope) },
                        openContinuation = { command -> openTransport(command, requiredScope = scope) },
                    ) { command -> openTransport(command, requiredScope = scope) }
                val chat =
                    ChatController(
                        guarded,
                        drafts(),
                        CoroutineScope(scope.coroutineContext + chatDispatcher),
                        state,
                        recovery,
                        history,
                        InboxTracker(profileId, inboxMetadata),
                    )
                setPhase(Phase.Ready(core, guarded, scope, Live(chat, history, core, scope)))
                true
            }
        }

    private suspend fun watchCore(
        attempt: Int,
        watch: suspend () -> Nothing,
    ): Nothing {
        try {
            watch()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            synchronized(lock) {
                val current = state.value
                if (current.phase is Phase.Ready) {
                    val reason = classify(failure)
                    log.info("SSH attempt=$attempt ready connection lost reason=${reason.label}")
                    setPhase(if (reason.retryable && current.trustFailure == null) Phase.Reconnecting else Phase.Disconnecting)
                }
            }
            throw failure
        }
    }

    private fun checkReady(scope: CoroutineScope) {
        scope.ensureActive()
        val ready = state.value.phase as? Phase.Ready
        if (ready?.scope !== scope || ready.core.isClosed) throw CancellationException()
        checkTrust()
    }

    private fun guarded(
        client: SessionClient,
        scope: CoroutineScope,
    ): SessionClient =
        object : SessionClient by client {
            override suspend fun history(
                session: LiveSession,
                cursor: HistoryCursor?,
                direction: HistoryDirection,
            ): LiveHistoryResult {
                checkReady(scope)
                val result = client.history(session, cursor, direction)
                checkReady(scope)
                return result
            }

            override suspend fun send(
                session: LiveSession,
                request: RequestId,
                text: String,
            ): SendOutcome {
                checkReady(scope)
                return client.send(session, request, text)
            }

            override suspend fun sendInSpace(
                spaceId: String,
                session: LiveSession,
                request: RequestId,
                text: String,
            ): SendOutcome {
                checkReady(scope)
                return client.sendInSpace(spaceId, session, request, text)
            }

            override suspend fun supportsImage(route: ImageRoute): Boolean =
                onImageLease(scope) {
                    checkReady(scope)
                    client.supportsImage(route).also { checkReady(scope) }
                }

            override suspend fun sendImage(
                route: ImageRoute,
                image: TerminalImage,
                caption: String,
                admit: () -> Boolean,
            ): TerminalImageResult =
                onImageLease(scope) {
                    checkReady(scope)
                    val caller = currentCoroutineContext()
                    client.sendImage(route, image, caption) {
                        synchronized(lock) {
                            caller.ensureActive()
                            checkReady(scope)
                            admit()
                        }
                    }
                }

            override suspend fun reconnect(session: LiveSession) {
                checkReady(scope)
                client.reconnect(session)
            }
        }

    // A composer can outlive the live connection. Cancel its I/O when either owner is gone.
    private suspend fun <T> onImageLease(
        scope: CoroutineScope,
        action: suspend () -> T,
    ): T {
        val job = scope.async(chatDispatcher) { runCatching { action() } }
        return try {
            job.await().getOrThrow()
        } finally {
            job.cancel()
        }
    }

    private suspend fun openTransport(
        command: Command,
        requiredScope: CoroutineScope? = null,
    ): ByteStreamTransport {
        check(command !is Command.Continuation || requiredScope != null)
        val context = currentCoroutineContext()

        fun checkCanOpen() {
            context.ensureActive()
            if (requiredScope != null) checkReady(requiredScope)
            when (state.value.phase) {
                Phase.Connecting, is Phase.Ready -> if (command != Command.CORE) checkTrust()
                Phase.Reconnecting -> checkTrust()
                else -> throw CancellationException()
            }
        }
        checkCanOpen()
        val transport =
            try {
                open(profileId, command)
            } catch (failure: HostTrustFailure) {
                synchronized(lock) {
                    context.ensureActive()
                    val current = state.value
                    if (requiredScope != null && (current.phase as? Phase.Ready)?.scope !== requiredScope) throw failure
                    when (current.phase) {
                        Phase.Connecting, Phase.Reconnecting, is Phase.Ready -> setState(current.copy(trustFailure = failure.reason))
                        else -> Unit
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

private val log = Logger.getLogger("KelpiConnection")
private val RETRY_DELAYS = longArrayOf(500, 1_000, 2_000, 4_000, 8_000)

private class CoreSessionsTimedOut : Exception("Core did not return a session list")

private data class ConnectionFailure(
    val label: String,
    val retryable: Boolean = false,
)

private fun classify(failure: Exception): ConnectionFailure =
    when (failure) {
        is HostTrustFailure -> {
            ConnectionFailure("HOST_KEY_${failure.reason}")
        }

        is SavedHostOpenException -> {
            ConnectionFailure(
                failure.reason.name,
                failure.reason == SavedHostOpenException.Reason.OPEN_TIMEOUT ||
                    failure.reason == SavedHostOpenException.Reason.CONNECTION_FAILED,
            )
        }

        is CoreHelloTimedOut -> {
            ConnectionFailure("CORE_HELLO_TIMEOUT", retryable = true)
        }

        is CoreSessionsTimedOut -> {
            ConnectionFailure("CORE_SESSIONS_TIMEOUT", retryable = true)
        }

        is CoreProbeTimedOut -> {
            ConnectionFailure("CORE_STATUS_TIMEOUT", retryable = true)
        }

        else -> {
            if (generateSequence<Throwable>(failure) { it.cause }.any { it is CoreTransportLost }) {
                ConnectionFailure("CORE_SSH_STREAM_LOST", retryable = true)
            } else {
                ConnectionFailure("CORE_OR_PROTOCOL_FAILED")
            }
        }
    }
