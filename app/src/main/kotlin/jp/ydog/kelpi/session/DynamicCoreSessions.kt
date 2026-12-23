package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.pi.PiAttachment
import jp.ydog.kelpi.pi.PiSessionClient
import jp.ydog.kelpi.pi.discoverPiAttachment
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Bind only terminals local to the Core reached through this SSH connection. */
internal class DynamicCoreSessions private constructor(
    private val core: HerdrSession,
    private val scope: CoroutineScope,
    private val openSocket: suspend (Int) -> ByteStreamTransport,
    initial: List<TerminalTarget>,
) : SessionClient {
    private val lock = Mutex()
    override val sessions = MutableStateFlow(initial.map { SessionOption(it, null, ChatUnavailableReason.CHECKING) })
    override val currentRun = MutableStateFlow<ChatRun?>(null)
    private var bindings = emptyMap<TerminalTarget, Binding>()

    @Volatile private var active: PiSessionClient? = null
    private var runCollector: Job? = null
    private val probeLimit = Semaphore(4)

    private data class Binding(
        val attachment: PiAttachment,
        val client: PiSessionClient,
        val requireForeground: Boolean,
    )

    private data class Candidates(
        val target: TerminalTarget,
        val pids: Set<Int>,
        val reason: ChatUnavailableReason?,
        val terminalPid: Int? = null,
    )

    private sealed interface ProbeAttempt {
        data class Attached(
            val attachment: PiAttachment,
        ) : ProbeAttempt

        data object Unavailable : ProbeAttempt

        data object Invalid : ProbeAttempt

        data object TimedOut : ProbeAttempt
    }

    private data class Probe(
        val candidate: Candidates,
        val attachments: List<PiAttachment>,
        val timedOut: Boolean,
        val invalid: Boolean,
    )

    companion object {
        suspend fun create(
            core: HerdrSession,
            scope: CoroutineScope,
            openSocket: suspend (Int) -> ByteStreamTransport,
        ): DynamicCoreSessions {
            val targets = listTargets(core)
            return DynamicCoreSessions(core, scope, openSocket, targets).also { client ->
                scope.launch {
                    while (true) {
                        try {
                            client.lock.withLock { client.refresh() }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            client.lock.withLock { client.clearBindings() }
                        }
                        delay(5_000)
                    }
                }
            }
        }

        private suspend fun listTargets(core: HerdrSession): List<TerminalTarget> =
            TerminalListRpc
                .list(core)
                .terminals
                .filter { it.state == "live" }
                .map { TerminalTarget(TerminalId(it.address)) }
                .distinct()
    }

    private suspend fun refresh() =
        coroutineScope {
            val targets = listTargets(core)
            sessions.value =
                targets.map { target ->
                    sessions.value.firstOrNull { it.terminal == target }
                        ?: SessionOption(target, null, ChatUnavailableReason.CHECKING)
                }
            val candidates = targets.map { target -> async { candidates(target) } }.awaitAll()
            val shared =
                candidates
                    .flatMap { c -> c.pids.map { it to c.target } }
                    .groupBy({ it.first }, { it.second })
                    .filterValues { it.distinct().size > 1 }
                    .keys
            val probes =
                candidates
                    .map { candidate ->
                        async {
                            val attempts =
                                candidate.pids
                                    .filterNot { it in shared }
                                    .map { pid ->
                                        async {
                                            var opened = false
                                            try {
                                                probeLimit.withPermit {
                                                    withTimeoutOrNull(5_000) {
                                                        val attachment =
                                                            discoverPiAttachment(
                                                                candidate.target,
                                                                requireProductionIdentity = true,
                                                                open = { openSocket(pid).also { opened = true } },
                                                            )
                                                        if (attachment.session.process.pid == pid) {
                                                            ProbeAttempt.Attached(attachment)
                                                        } else {
                                                            ProbeAttempt.Invalid
                                                        }
                                                    } ?: ProbeAttempt.TimedOut
                                                }
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (failure: HostTrustFailure) {
                                                throw failure
                                            } catch (_: Exception) {
                                                if (opened) ProbeAttempt.Invalid else ProbeAttempt.Unavailable
                                            }
                                        }
                                    }.awaitAll()
                            Probe(
                                candidate,
                                attempts.filterIsInstance<ProbeAttempt.Attached>().map { it.attachment },
                                ProbeAttempt.TimedOut in attempts,
                                ProbeAttempt.Invalid in attempts,
                            )
                        }
                    }.awaitAll()
            val next = mutableMapOf<TerminalTarget, Binding>()
            val options =
                probes.map { probe ->
                    val candidate = probe.candidate
                    val attachment = probe.attachments.singleOrNull()
                    val ambiguous = candidate.pids.any { it in shared } || probe.attachments.size > 1 || probe.timedOut
                    if (!ambiguous && !probe.invalid && attachment != null) {
                        val previous = bindings[candidate.target]
                        val current =
                            previous
                                ?.client
                                ?.sessions
                                ?.value
                                ?.singleOrNull()
                                ?.chat
                        val requireForeground = attachment.session.process.pid != candidate.terminalPid
                        val binding =
                            if (previous != null && current == attachment.session && previous.requireForeground == requireForeground) {
                                previous.copy(attachment = attachment)
                            } else {
                                Binding(
                                    attachment,
                                    PiSessionClient(attachment, scope, requireForeground = requireForeground) {
                                        openSocket(attachment.session.process.pid)
                                    },
                                    requireForeground,
                                )
                            }
                        next[candidate.target] = binding
                        SessionOption(candidate.target, attachment.session)
                    } else {
                        SessionOption(
                            candidate.target,
                            null,
                            when {
                                ambiguous -> ChatUnavailableReason.AMBIGUOUS
                                probe.invalid -> ChatUnavailableReason.INVALID_BINDING
                                candidate.reason != null -> candidate.reason
                                else -> ChatUnavailableReason.EXTENSION_OR_FORWARDING
                            },
                        )
                    }
                }
            bindings = next
            sessions.value = options
        }

    private suspend fun candidates(target: TerminalTarget): Candidates {
        if ('/' in target.id.value) {
            return Candidates(target, emptySet(), ChatUnavailableReason.REMOTE_MACHINE)
        }
        val record =
            try {
                withTimeoutOrNull(5_000) { TerminalGetRpc.get(core, target.id.value) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        if (record == null || record.state != "live" || record.address != target.id.value) {
            return Candidates(target, emptySet(), ChatUnavailableReason.INVALID_BINDING)
        }
        val pid = (record.pid as? OptionalNullable.Value)?.value?.takeIf { it <= Int.MAX_VALUE.toUInt() }?.toInt()
        val foreground = (record.foreground as? OptionalNullable.Value)?.value?.pid
        val pids = setOfNotNull(pid?.takeIf { it > 0 }, foreground?.takeIf { it > 0 })
        return Candidates(target, pids, if (pids.isEmpty()) ChatUnavailableReason.INVALID_BINDING else null, pid)
    }

    override suspend fun send(
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome {
        var acquired = false
        try {
            if (withTimeoutOrNull(10_000) {
                    lock.lock()
                    acquired = true
                    true
                } != true
            ) {
                return SendOutcome.Rejected("session discovery is busy; try again")
            }
            if (currentRun.value is ChatRun.Interrupted || currentRun.value is ChatRun.Receiving) {
                return SendOutcome.Rejected("run in progress or unconfirmed")
            }
            try {
                if (withTimeoutOrNull(10_000) {
                        refresh()
                        true
                    } != true
                ) {
                    clearBindings()
                    return SendOutcome.Rejected("session discovery timed out; try again")
                }
            } catch (failure: HostTrustFailure) {
                clearBindings()
                throw failure
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                clearBindings()
                return SendOutcome.Stale
            }
            val binding = bindings[session.terminal] ?: return SendOutcome.Stale
            if (binding.attachment.session != session) return SendOutcome.Stale
            active = binding.client
            runCollector?.cancel()
            runCollector =
                scope.launch {
                    binding.client.currentRun.collect { run ->
                        if (active === binding.client) currentRun.value = run
                    }
                }
            val result = binding.client.send(session, request, text)
            currentRun.value = binding.client.currentRun.value
            return result
        } finally {
            if (acquired) lock.unlock()
        }
    }

    private fun clearBindings() {
        bindings = emptyMap()
        sessions.value = sessions.value.map { SessionOption(it.terminal, null, ChatUnavailableReason.CHECKING) }
    }

    override suspend fun reconnect() {
        var acquired = false
        try {
            if (withTimeoutOrNull(10_000) {
                    lock.lock()
                    acquired = true
                    true
                } != true
            ) {
                return
            }
            active?.reconnect()
            currentRun.value = active?.currentRun?.value
        } finally {
            if (acquired) lock.unlock()
        }
    }
}
