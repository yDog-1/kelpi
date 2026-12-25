package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.SessionException
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.kelpi.pi.PiSessionClient
import jp.ydog.kelpi.pi.discoverPiAttachment
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal interface ConnectedCore {
    val isClosed: Boolean
    val terminal: TerminalAttach

    suspend fun awaitClosure(): Nothing

    suspend fun monitorLiveness(): Nothing

    suspend fun sessions(
        scope: CoroutineScope,
        turns: PiTurnCheckpoints? = null,
    ): SessionClient
}

internal class CoreConnection private constructor(
    private val structuredTarget: TerminalTarget?,
    private val openCore: suspend () -> ByteStreamTransport,
    private val openBridge: suspend () -> ByteStreamTransport,
    private val openSocket: (suspend (Int) -> ByteStreamTransport)?,
    private val inventorySource: (HerdrSession) -> Flow<CoreInventory>?,
    private val liveness: CoreLiveness,
) {
    constructor(
        structuredTarget: TerminalTarget?,
        openCore: suspend () -> ByteStreamTransport,
        openBridge: suspend () -> ByteStreamTransport,
        liveness: CoreLiveness = CoreLiveness(),
    ) : this(structuredTarget, openCore, openBridge, null, { null }, liveness)

    constructor(
        openCore: suspend () -> ByteStreamTransport,
        inventorySource: (HerdrSession) -> Flow<CoreInventory>? = { null },
        openSocket: suspend (Int) -> ByteStreamTransport,
    ) : this(null, openCore, { error("legacy bridge unavailable") }, openSocket, inventorySource, CoreLiveness())

    suspend fun withCore(use: suspend (ConnectedCore) -> Unit) {
        val transport = openCore()
        try {
            val core =
                withTimeoutOrNull(10_000) { HerdrSession.connect(ObservedCoreTransport(transport), framed = true) }
                    ?: throw CoreHelloTimedOut()
            try {
                use(SdkConnectedCore(core))
            } finally {
                withContext(NonCancellable) { core.close() }
            }
        } finally {
            transport.close()
        }
    }

    private inner class SdkConnectedCore(
        private val core: HerdrSession,
    ) : ConnectedCore {
        override val isClosed: Boolean get() = core.isClosed
        override val terminal: TerminalAttach = sdkTerminalAttach(core)

        override suspend fun awaitClosure(): Nothing {
            try {
                // This is the sole consumer of the SDK notification queue. Add a dispatcher
                // here before introducing notification consumers; competing reads lose events.
                while (true) core.receiveNotification()
            } catch (failure: SessionException) {
                throw CoreClosed(failure)
            }
        }

        override suspend fun monitorLiveness(): Nothing {
            while (true) {
                delay(liveness.intervalMillis)
                if (!statusResponded() && !statusResponded()) throw CoreProbeTimedOut()
            }
        }

        private suspend fun statusResponded(): Boolean =
            withTimeoutOrNull(liveness.deadlineMillis) {
                try {
                    core.call("server.status")
                    true
                } catch (_: RpcException) {
                    true
                }
            } ?: false

        override suspend fun sessions(
            scope: CoroutineScope,
            turns: PiTurnCheckpoints?,
        ): SessionClient {
            if (openSocket != null) {
                return DynamicCoreSessions.create(
                    core,
                    scope,
                    nowMillis = { System.nanoTime() / 1_000_000 },
                    turns = turns,
                    inventory = inventorySource(core),
                    openSocket = openSocket,
                )
            }
            val targets =
                TerminalListRpc
                    .list(core)
                    .terminals
                    .filter { it.state == "live" }
                    .map { TerminalTarget(TerminalId(it.address)) }
            val attachment =
                structuredTarget?.takeIf { it in targets }?.let { target ->
                    val details = TerminalGetRpc.get(core, target.id.value)
                    val pid = (details.pid as? OptionalNullable.Value)?.value
                    val identity =
                        try {
                            withTimeoutOrNull(5_000) { discoverPiAttachment(target, open = openBridge) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (untrusted: HostTrustFailure) {
                            throw untrusted
                        } catch (_: Exception) {
                            null
                        }
                    identity?.takeIf {
                        details.state == "live" && pid ==
                            it.session.process.pid
                                .toUInt()
                    }
                }
            val live = attachment?.session
            val pi = attachment?.let { PiSessionClient(it, scope, open = openBridge) }
            return CoreSessions(targets.map { target -> SessionOption(target, live?.takeIf { it.terminal == target }) }, pi, scope)
        }
    }
}

internal data class CoreLiveness(
    val intervalMillis: Long = 30_000,
    val deadlineMillis: Long = 8_000,
)

internal class CoreClosed(
    cause: Throwable,
) : Exception("Core connection closed", cause)

internal class CoreHelloTimedOut : Exception("Core hello did not respond")

internal class CoreProbeTimedOut : Exception("Core status did not respond")

internal class CoreTransportLost(
    cause: Throwable? = null,
) : Exception("Core SSH stream ended", cause)

// The SDK reports both stream loss and protocol errors as SessionException. Tag observable stream
// loss at the byte boundary; do not infer it from SDK messages or compete with the SDK reader.
private class ObservedCoreTransport(
    private val transport: ByteStreamTransport,
) : ByteStreamTransport by transport {
    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        observe {
            transport.read(destination, offset, length).also { if (it == -1 && length != 0) throw CoreTransportLost() }
        }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int =
        observe {
            transport.write(source, offset, length)
        }

    private inline fun observe(operation: () -> Int): Int =
        try {
            operation()
        } catch (closed: SshTransportException.SessionClosed) {
            throw CoreTransportLost(closed)
        }
}

private class CoreSessions(
    options: List<SessionOption>,
    private val pi: PiSessionClient?,
    scope: CoroutineScope,
) : SessionClient {
    override val sessions =
        pi
            ?.sessions
            ?.map { updated ->
                options.map { option -> updated.firstOrNull { it.terminal == option.terminal } ?: option }
            }?.stateIn(scope, SharingStarted.Eagerly, options) ?: MutableStateFlow(options)
    override val runs = pi?.runs ?: MutableStateFlow<Map<ChatSessionKey, ChatRun>>(emptyMap())

    override suspend fun send(
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome = pi?.send(session, request, text) ?: SendOutcome.Stale

    override suspend fun reconnect(session: LiveSession) {
        pi?.reconnect(session)
    }
}
