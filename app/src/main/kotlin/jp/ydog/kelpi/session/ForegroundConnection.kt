package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.SessionException
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * Keep one instance per saved profile ID in a scope that outlives view recreation.
 * The opener must use the saved pin for both commands and report rejection as [HostTrustFailure].
 */
internal class ForegroundConnection(
    val profileId: UUID,
    private val profile: HostProfile,
    private val lifetime: CoroutineScope,
    private val structuredTarget: TerminalTarget?,
    private val open: suspend (HostProfile, Command) -> ByteStreamTransport,
) {
    enum class Command(
        val executable: String,
    ) {
        CORE("kelpi-s05-core"),
        BRIDGE("kelpi-s05-pi"),
    }

    sealed interface Phase {
        data object Disconnected : Phase

        data object Connecting : Phase

        data object Disconnecting : Phase

        data object Failed : Phase

        data object Closed : Phase

        data class Ready(
            val core: HerdrSession,
            val client: SessionClient,
            val scope: CoroutineScope,
        ) : Phase
    }

    data class State(
        val phase: Phase = Phase.Disconnected,
        val trustFailure: HostTrustFailure.Reason? = null,
    )

    private val lock = Any()
    private val trustCheck = Mutex()
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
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
                    synchronized(lock) {
                        ensureActive()
                        if (state.value.phase !== ready) return@synchronized false
                        mutableState.value = State(ready)
                        true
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
        synchronized(lock) { mutableState.value = State(Phase.Closed) }
    }

    /** Revoke this instance before removing its profile. Like [disconnect], joins the connection. */
    suspend fun close() {
        revoke()
        disconnect()
    }

    private suspend fun runConnection() {
        val coreConnection =
            CoreConnection(
                structuredTarget,
                { openTransport(Command.CORE) },
                { openTransport(Command.BRIDGE) },
            )
        coreConnection.withCore { core ->
            coroutineScope {
                launch(start = CoroutineStart.UNDISPATCHED) { watchCoreClosure(core) }
                val client = checkNotNull(withTimeoutOrNull(15_000) { coreConnection.sessions(core, this@coroutineScope) })
                synchronized(lock) {
                    ensureActive()
                    if (state.value.phase != Phase.Connecting) throw CancellationException()
                    check(!core.isClosed)
                    mutableState.value = State(Phase.Ready(core, guarded(client, this), this))
                }
            }
        }
    }

    private suspend fun watchCoreClosure(core: HerdrSession) {
        try {
            // The pinned SDK has no awaitClosed API. Session closure closes this notification
            // queue with a SessionException. This owner does not subscribe to notifications.
            while (true) core.receiveNotification()
        } catch (failure: SessionException) {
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
                if ((state.value.phase as? Phase.Ready)?.scope !== scope) throw CancellationException()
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

            override suspend fun reconnect() {
                checkReady()
                client.reconnect()
            }
        }

    private suspend fun openTransport(command: Command): ByteStreamTransport {
        val context = currentCoroutineContext()

        fun checkCanOpen() {
            context.ensureActive()
            when (state.value.phase) {
                Phase.Connecting -> Unit
                is Phase.Ready -> if (command == Command.BRIDGE) checkTrust()
                else -> throw CancellationException()
            }
        }
        checkCanOpen()
        val transport =
            try {
                open(profile, command)
            } catch (failure: HostTrustFailure) {
                synchronized(lock) {
                    if (state.value.phase != Phase.Closed) {
                        mutableState.value = state.value.copy(trustFailure = failure.reason)
                    }
                }
                throw failure
            }
        try {
            checkCanOpen()
            return transport
        } catch (failure: Exception) {
            transport.close()
            throw failure
        }
    }

    private fun checkTrust() {
        state.value.trustFailure?.let { throw HostTrustFailure(it) }
    }

    private fun setPhase(phase: Phase) {
        mutableState.value = state.value.copy(phase = phase)
    }
}
