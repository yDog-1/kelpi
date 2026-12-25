package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.compat.herdrapp.HerdrAppLayout
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.Terminal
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement

/** Bind only terminals local to the Core reached through this SSH connection. */
internal class DynamicCoreSessions private constructor(
    private val core: HerdrSession,
    private val scope: CoroutineScope,
    private val openSocket: suspend (Int) -> ByteStreamTransport,
    initial: List<TerminalTarget>,
    private val nowMillis: () -> Long,
    private val turns: PiTurnCheckpoints?,
    private val watchesInventory: Boolean,
) : SessionClient {
    private val stateLock = Mutex()
    private val targetLocks = mutableMapOf<TerminalTarget, Mutex>()
    private val probeLimit = Semaphore(4)
    override val layout = MutableStateFlow(LayoutState())
    override val inventoryFreshness = MutableStateFlow(if (watchesInventory) InventoryFreshness.UNKNOWN else InventoryFreshness.CURRENT)
    private val refreshRequested = Channel<Unit>(Channel.CONFLATED)
    private var watchedTargets = initial
    private var watchedLayout = LayoutState()
    private var watchedLayoutRevision = 0L
    private var rejectedMembership: Pair<String, TerminalTarget>? = null
    override val sessions = MutableStateFlow(initial.map { SessionOption(it, null, ChatUnavailableReason.CHECKING) })
    override val runs = MutableStateFlow<Map<ChatSessionKey, ChatRun>>(emptyMap())
    private var bindings = emptyMap<TerminalTarget, Binding>()
    private val clients = mutableMapOf<ChatSessionKey, PiSessionClient>()
    private val collectors = mutableMapOf<ChatSessionKey, Job>()
    private val negativeUntil = linkedMapOf<Int, Long>()
    private var positive = emptyMap<TerminalTarget, PositiveDiscovery>()
    private var generation = 0L
    private var snapshotGeneration = 0L
    private var workingTargets = emptySet<TerminalTarget>()
    private var layoutGeneration = 0L
    private var lastLayoutDocument: JsonElement? = null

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
        val verified: Boolean = true,
    )

    private sealed interface Attempt {
        data class Attached(
            val attachment: PiAttachment,
        ) : Attempt

        data object Unavailable : Attempt

        data object Invalid : Attempt

        data object TimedOut : Attempt
    }

    private data class Discovery(
        val candidate: Candidates,
        val attachment: PiAttachment?,
        val reason: ChatUnavailableReason?,
    )

    private data class PositiveDiscovery(
        val discovery: Discovery,
        val verifiedAt: Long,
    )

    companion object {
        suspend fun create(
            core: HerdrSession,
            scope: CoroutineScope,
            openSocket: suspend (Int) -> ByteStreamTransport,
        ): DynamicCoreSessions = create(core, scope, nowMillis = { System.nanoTime() / 1_000_000 }, openSocket = openSocket)

        suspend fun create(
            core: HerdrSession,
            scope: CoroutineScope,
            turns: PiTurnCheckpoints?,
            openSocket: suspend (Int) -> ByteStreamTransport,
        ): DynamicCoreSessions = create(core, scope, nowMillis = { System.nanoTime() / 1_000_000 }, turns = turns, openSocket = openSocket)

        suspend fun create(
            core: HerdrSession,
            scope: CoroutineScope,
            nowMillis: () -> Long,
            turns: PiTurnCheckpoints? = null,
            inventory: Flow<CoreInventory>? = null,
            openSocket: suspend (Int) -> ByteStreamTransport,
        ): DynamicCoreSessions {
            val targets = if (inventory == null) liveTerminals(core).targets() else emptyList()
            return DynamicCoreSessions(core, scope, openSocket, targets, nowMillis, turns, inventory != null).also { client ->
                if (inventory != null) scope.launch { inventory.collect(client::acceptInventory) }
                scope.launch {
                    while (true) {
                        try {
                            client.refresh()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // A failed background sample must not erase a healthy binding.
                        }
                        if (inventory == null) delay(5_000) else withTimeoutOrNull(5_000) { client.refreshRequested.receive() }
                    }
                }
            }
        }

        private suspend fun liveTerminals(core: HerdrSession): List<Terminal> =
            TerminalListRpc.list(core).terminals.filter { it.state == "live" }

        private fun List<Terminal>.targets(): List<TerminalTarget> = map { TerminalTarget(TerminalId(it.address)) }.distinct()
    }

    private suspend fun sample(targets: List<TerminalTarget>): List<Candidates> =
        coroutineScope {
            targets.map { target -> async { candidates(target) } }.awaitAll()
        }

    private suspend fun readLayoutDocument(): JsonElement? =
        try {
            withTimeoutOrNull(5_000) { DocGetRpc.get(core, "herdr-app").value }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private suspend fun discover(
        candidate: Candidates,
        all: List<Candidates>,
        backgroundVersion: Long? = null,
    ): Discovery =
        coroutineScope {
            val background = backgroundVersion != null
            val shared = candidate.pids.any { pid -> all.any { it.target != candidate.target && pid in it.pids } }
            if (shared) return@coroutineScope Discovery(candidate, null, ChatUnavailableReason.AMBIGUOUS)
            val attempts =
                candidate.pids
                    .map { pid ->
                        async {
                            if (background && stateLock.withLock { (negativeUntil[pid] ?: 0L) > nowMillis() }) {
                                return@async Attempt.Unavailable
                            }
                            var opened = false
                            val attempt =
                                try {
                                    val probe: suspend () -> Attempt = {
                                        withTimeoutOrNull(5_000) {
                                            val attachment =
                                                discoverPiAttachment(candidate.target, requireProductionIdentity = true) {
                                                    openSocket(pid).also { opened = true }
                                                }
                                            if (attachment.session.process.pid == pid) Attempt.Attached(attachment) else Attempt.Invalid
                                        } ?: Attempt.TimedOut
                                    }
                                    if (background) probeLimit.withPermit { probe() } else probe()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: HostTrustFailure) {
                                    throw failure
                                } catch (_: Exception) {
                                    if (opened) Attempt.Invalid else Attempt.Unavailable
                                }
                            if (background) {
                                stateLock.withLock {
                                    if (backgroundVersion != generation) return@withLock
                                    if (attempt == Attempt.Unavailable) {
                                        negativeUntil.remove(pid)
                                        while (negativeUntil.size >= 256) negativeUntil.remove(negativeUntil.keys.first())
                                        negativeUntil[pid] = nowMillis() + 60_000
                                    } else if (attempt is Attempt.Attached) {
                                        negativeUntil.remove(pid)
                                    }
                                }
                            }
                            attempt
                        }
                    }.awaitAll()
            val attachments = attempts.filterIsInstance<Attempt.Attached>().map { it.attachment }
            val reason =
                when {
                    attempts.any { it == Attempt.TimedOut } || attachments.size > 1 -> ChatUnavailableReason.AMBIGUOUS
                    Attempt.Invalid in attempts -> ChatUnavailableReason.INVALID_BINDING
                    attachments.size == 1 -> null
                    else -> candidate.reason ?: ChatUnavailableReason.EXTENSION_OR_FORWARDING
                }
            Discovery(candidate, if (reason == null) attachments.single() else null, reason)
        }

    private suspend fun acceptInventory(snapshot: CoreInventory) {
        stateLock.withLock {
            val targets = snapshot.targets ?: watchedTargets
            val targetsChanged = watchedTargets != targets
            val freshnessChanged = inventoryFreshness.value != snapshot.freshness
            if (targetsChanged || freshnessChanged) {
                generation++
                snapshotGeneration++
                if (snapshot.freshness == InventoryFreshness.CURRENT) refreshRequested.trySend(Unit)
            }
            if (targetsChanged) {
                watchedTargets = targets
                bindings = bindings.filterKeys { it in targets }
                positive = positive.filterKeys { it in targets }
                workingTargets = workingTargets.intersect(targets.toSet())
                val options = sessions.value.associateBy { it.terminal }
                sessions.value = targets.map { options[it] ?: SessionOption(it, null, ChatUnavailableReason.CHECKING) }
            }
            inventoryFreshness.value = snapshot.freshness
            if (snapshot.freshness != InventoryFreshness.CURRENT) clearWorking()
            if (targetsChanged || watchedLayout != snapshot.layout) watchedLayoutRevision++
            watchedLayout = snapshot.layout
            layout.value = watchedLayout.copy(current = watchedLayout.current && rejectedMembership == null)
        }
    }

    private fun clearWorking() {
        workingTargets = emptySet()
        sessions.value = sessions.value.map { it.copy(coreWorking = false) }
    }

    internal suspend fun refresh() {
        val (version, snapshotVersion, layoutVersion) =
            stateLock.withLock {
                if (watchesInventory && inventoryFreshness.value != InventoryFreshness.CURRENT) return
                Triple(++generation, ++snapshotGeneration, ++layoutGeneration)
            }
        try {
            refreshSample(version, snapshotVersion, layoutVersion)
        } catch (failure: HostTrustFailure) {
            stateLock.withLock { positive = emptyMap() }
            throw failure
        }
    }

    private suspend fun refreshSample(
        version: Long,
        snapshotVersion: Long,
        layoutVersion: Long,
    ) {
        val terminals =
            try {
                liveTerminals(core)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                stateLock.withLock {
                    if (snapshotVersion == snapshotGeneration) {
                        clearWorking()
                        if (!watchesInventory) inventoryFreshness.value = InventoryFreshness.STALE
                    }
                    if (!watchesInventory && layoutVersion == layoutGeneration) layout.value = layout.value.copy(current = false)
                }
                throw failure
            }
        val working =
            terminals
                .mapNotNull { terminal ->
                    val status = (terminal.status as? OptionalNullable.Value)?.value
                    if (status?.state == "working" && (status.app as? Optional.Value)?.value == "pi") {
                        TerminalTarget(TerminalId(terminal.address))
                    } else {
                        null
                    }
                }.toSet()
        val targets =
            stateLock.withLock {
                if (snapshotVersion == snapshotGeneration &&
                    (!watchesInventory || inventoryFreshness.value == InventoryFreshness.CURRENT)
                ) {
                    workingTargets = working
                    if (!watchesInventory) inventoryFreshness.value = InventoryFreshness.CURRENT
                    sessions.value = sessions.value.map { it.copy(coreWorking = it.terminal in workingTargets) }
                }
                if (watchesInventory) {
                    if (inventoryFreshness.value != InventoryFreshness.CURRENT) return
                    watchedTargets
                } else {
                    terminals.targets()
                }
            }
        if (!watchesInventory) {
            scope.launch {
                val document = readLayoutDocument()
                stateLock.withLock {
                    if (layoutVersion != layoutGeneration) return@withLock
                    val currentDocument = document ?: lastLayoutDocument ?: return@withLock
                    lastLayoutDocument = currentDocument
                    layout.value = LayoutState(HerdrAppLayout.resolve(terminals, currentDocument), current = document != null)
                }
            }
        } else {
            recheckRejectedMembership()
        }
        val candidates = sample(targets)
        val cached =
            stateLock.withLock {
                if (version != generation) return
                val byTarget = candidates.associateBy { it.target }
                positive = positive.filter { (target, entry) -> byTarget[target] == entry.discovery.candidate }
                val now = nowMillis()
                positive.filter { (target, entry) ->
                    val age = now - entry.verifiedAt
                    val candidate = entry.discovery.candidate
                    val shared = candidate.pids.any { pid -> candidates.any { it.target != target && pid in it.pids } }
                    val current =
                        bindings[target]
                            ?.client
                            ?.sessions
                            ?.value
                            ?.singleOrNull()
                            ?.chat
                    age in 0 until 15_000 && !shared && !hasPendingRun(current) && current == entry.discovery.attachment?.session
                }
            }
        val verifiedAt = nowMillis()
        val discoveries =
            coroutineScope {
                candidates
                    .map { candidate ->
                        async { cached[candidate.target]?.discovery ?: discover(candidate, candidates, backgroundVersion = version) }
                    }.awaitAll()
            }
        stateLock.withLock {
            if (version != generation) return
            if (cached.any { (target, entry) ->
                    val current =
                        bindings[target]
                            ?.client
                            ?.sessions
                            ?.value
                            ?.singleOrNull()
                            ?.chat
                    hasPendingRun(current) || current != entry.discovery.attachment?.session
                }
            ) {
                positive = positive - cached.keys
                return
            }
            positive =
                discoveries
                    .mapNotNull { discovery ->
                        if (discovery.attachment == null || hasPendingRun(discovery.attachment.session)) {
                            null
                        } else {
                            discovery.candidate.target to (cached[discovery.candidate.target] ?: PositiveDiscovery(discovery, verifiedAt))
                        }
                    }.toMap()
            val next = mutableMapOf<TerminalTarget, Binding>()
            val options =
                discoveries.map { discovery ->
                    val attachment = discovery.attachment
                    if (attachment == null) {
                        SessionOption(discovery.candidate.target, null, discovery.reason, discovery.candidate.target in workingTargets)
                    } else {
                        val key = attachment.session.key
                        val restored = (turns?.get(key) as? PiTurnCheckpoint.Interrupted)?.takeIf { key !in clients }
                        val binding = bindingFor(discovery, restored)
                        if (restored != null) {
                            clients[key] = binding.client
                            runs.value = runs.value + (key to restored.run)
                        }
                        next[discovery.candidate.target] = binding
                        SessionOption(
                            discovery.candidate.target,
                            attachment.session,
                            coreWorking = discovery.candidate.target in workingTargets,
                        )
                    }
                }
            bindings = next
            sessions.value = options
            val abandoned =
                clients
                    .filter { (key, client) ->
                        runs.value[key] is ChatRun.Settled && next[key.terminal]?.client !== client
                    }.keys
                    .toList()
            abandoned.forEach { key ->
                clients.remove(key)
                collectors.remove(key)?.cancel()
            }
            val obsolete =
                runs.value
                    .filter { (key, run) ->
                        val replacement = next[key.terminal]?.attachment?.session?.key
                        run is ChatRun.Settled && replacement != null && replacement != key
                    }.keys
            runs.value = runs.value - obsolete
        }
    }

    private fun hasPendingRun(session: LiveSession?): Boolean =
        session != null && session.key in clients && runs.value[session.key] !is ChatRun.Settled

    // Called with stateLock held. A client with an interrupted run must survive replacement discovery.
    private fun bindingFor(
        discovery: Discovery,
        restored: PiTurnCheckpoint.Interrupted? = null,
    ): Binding {
        val attachment = checkNotNull(discovery.attachment)
        val foreground = attachment.session.process.pid != discovery.candidate.terminalPid
        val previous = bindings[discovery.candidate.target]
        val current =
            previous
                ?.client
                ?.sessions
                ?.value
                ?.singleOrNull()
                ?.chat
        val client =
            if (restored == null && previous != null && current == attachment.session && previous.requireForeground == foreground) {
                previous.client
            } else {
                PiSessionClient(attachment, scope, requireForeground = foreground, turns = turns, restoredTurn = restored) {
                    openSocket(attachment.session.process.pid)
                }
            }
        return Binding(attachment, client, foreground)
    }

    private suspend fun candidates(target: TerminalTarget): Candidates {
        if ('/' in target.id.value) return Candidates(target, emptySet(), ChatUnavailableReason.REMOTE_MACHINE)
        val record =
            try {
                withTimeoutOrNull(5_000) { TerminalGetRpc.get(core, target.id.value) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: HostTrustFailure) {
                throw failure
            } catch (_: Exception) {
                null
            }
        if (record == null || record.address != target.id.value) {
            return Candidates(target, emptySet(), ChatUnavailableReason.INVALID_BINDING, verified = false)
        }
        if (record.state != "live") return Candidates(target, emptySet(), ChatUnavailableReason.INVALID_BINDING)
        val pid = (record.pid as? OptionalNullable.Value)?.value?.takeIf { it <= Int.MAX_VALUE.toUInt() }?.toInt()
        val foreground = (record.foreground as? OptionalNullable.Value)?.value?.pid
        val pids = setOfNotNull(pid?.takeIf { it > 0 }, foreground?.takeIf { it > 0 })
        return Candidates(target, pids, if (pids.isEmpty()) ChatUnavailableReason.INVALID_BINDING else null, pid)
    }

    private suspend fun selected(target: TerminalTarget): Discovery? {
        val all = sample(liveTerminals(core).targets())
        val candidate = all.firstOrNull { it.target == target } ?: return null
        return when {
            !candidate.verified -> Discovery(candidate, null, ChatUnavailableReason.INVALID_BINDING)
            all.any { !it.verified } -> Discovery(candidate, null, ChatUnavailableReason.AMBIGUOUS)
            else -> discover(candidate, all)
        }
    }

    // Invalidate any background result started before this action verified the socket candidates.
    private fun discardCachedProbes(candidate: Candidates) {
        generation++
        positive = positive - candidate.target
        negativeUntil.keys.removeAll(candidate.pids)
    }

    private suspend fun targetLock(target: TerminalTarget): Mutex =
        stateLock.withLock {
            targetLocks.getOrPut(target) { Mutex() }
        }

    private suspend fun recheckRejectedMembership() {
        val (rejected, observed) =
            stateLock.withLock {
                val rejected = rejectedMembership ?: return
                if (!watchedLayout.current) return
                rejected to watchedLayout
            }
        val (space, target) = rejected
        if (observed.snapshot?.hasPaneMembership(space, target.id.value) == true && !verifySpaceMembership(space, target)) return
        stateLock.withLock {
            if (rejectedMembership === rejected && watchedLayout == observed) {
                rejectedMembership = null
                layout.value = watchedLayout
            }
        }
    }

    private suspend fun verifySpaceMembership(
        spaceId: String,
        target: TerminalTarget,
    ): Boolean =
        try {
            withTimeoutOrNull(5_000) {
                val terminal = TerminalGetRpc.get(core, target.id.value)
                if (terminal.address != target.id.value || terminal.state != "live") return@withTimeoutOrNull false
                val document = DocGetRpc.get(core, "herdr-app").value
                val layout = HerdrAppLayout.resolve(listOf(terminal), document)
                layout.hasPaneMembership(spaceId, terminal.address)
            } == true
        } catch (failure: HostTrustFailure) {
            throw failure
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }

    override suspend fun send(
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome = send(session, request, text, spaceId = null)

    override suspend fun sendInSpace(
        spaceId: String,
        session: LiveSession,
        request: RequestId,
        text: String,
    ): SendOutcome = send(session, request, text, spaceId)

    private suspend fun send(
        session: LiveSession,
        request: RequestId,
        text: String,
        spaceId: String?,
    ): SendOutcome =
        targetLock(session.terminal).withLock {
            val layoutRevision =
                stateLock.withLock {
                    generation++
                    positive = positive - session.terminal
                    watchedLayoutRevision
                }
            if (runs.value[session.key]?.let { it !is ChatRun.Settled } == true) {
                return@withLock SendOutcome.Rejected("run in progress or unconfirmed")
            }
            val discovery =
                try {
                    withTimeoutOrNull(10_000) { selected(session.terminal) }
                } catch (failure: HostTrustFailure) {
                    throw failure
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: return@withLock SendOutcome.Stale
            val selectedBinding =
                stateLock.withLock {
                    if (watchesInventory && session.terminal !in watchedTargets) return@withLock null
                    discardCachedProbes(discovery.candidate)
                    val binding = discovery.attachment?.let { bindingFor(discovery) }
                    bindings = bindings - session.terminal + listOfNotNull(binding?.let { session.terminal to it })
                    val replacement = discovery.attachment?.session?.key
                    if (replacement != null) {
                        val obsolete =
                            runs.value
                                .filter { (key, run) ->
                                    key.terminal == session.terminal && key != replacement && run is ChatRun.Settled
                                }.keys
                        obsolete.forEach { key ->
                            clients.remove(key)
                            collectors.remove(key)?.cancel()
                        }
                        runs.value = runs.value - obsolete
                    }
                    val coreWorking = session.terminal in workingTargets
                    val option = SessionOption(session.terminal, discovery.attachment?.session, discovery.reason, coreWorking)
                    sessions.value =
                        if (sessions.value.any { it.terminal == session.terminal }) {
                            sessions.value.map { if (it.terminal == session.terminal) option else it }
                        } else {
                            sessions.value + option
                        }
                    binding
                }
            if (discovery.attachment?.session != session || selectedBinding == null) return@withLock SendOutcome.Stale
            if (spaceId != null && !verifySpaceMembership(spaceId, session.terminal)) {
                stateLock.withLock {
                    layoutGeneration++
                    if (watchesInventory) rejectedMembership = spaceId to session.terminal
                    layout.value = layout.value.copy(current = false)
                }
                return@withLock SendOutcome.Rejected("Space membership unverified. To send directly, select the agent in All terminals.")
            }
            val binding =
                stateLock.withLock {
                    if (!catalogAllowsSend(session.terminal, spaceId, layoutRevision)) return@withLock null
                    selectedBinding.also { binding ->
                        clients[session.key] = binding.client
                        runs.value = runs.value - session.key
                        collectors.remove(session.key)?.cancel()
                        collectors[session.key] =
                            scope.launch {
                                binding.client.runs.collect {
                                    stateLock.withLock {
                                        if (clients[session.key] === binding.client) {
                                            runs.value = runs.value - session.key + binding.client.runs.value
                                        }
                                    }
                                }
                            }
                    }
                } ?: return@withLock SendOutcome.Stale
            val result =
                binding.client.sendIf(session, request, text) {
                    stateLock.withLock { catalogAllowsSend(session.terminal, spaceId, layoutRevision) }
                }
            stateLock.withLock {
                if (clients[session.key] === binding.client) {
                    runs.value = runs.value - session.key + binding.client.runs.value
                    if (binding.client.runs.value[session.key] == null) {
                        clients.remove(session.key)
                        collectors.remove(session.key)?.cancel()
                    }
                }
            }
            result
        }

    private fun catalogAllowsSend(
        terminal: TerminalTarget,
        spaceId: String?,
        layoutRevision: Long,
    ): Boolean = !watchesInventory || (terminal in watchedTargets && (spaceId == null || layoutRevision == watchedLayoutRevision))

    override suspend fun reconnect(session: LiveSession) =
        targetLock(session.terminal).withLock {
            stateLock.withLock {
                generation++
                positive = positive - session.terminal
            }
            val client = stateLock.withLock { clients[session.key] } ?: return@withLock
            if (runs.value[session.key] !is ChatRun.Interrupted) return@withLock
            val discovery =
                try {
                    withTimeoutOrNull(10_000) { selected(session.terminal) }
                } catch (failure: HostTrustFailure) {
                    throw failure
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                } ?: return@withLock
            stateLock.withLock { discardCachedProbes(discovery.candidate) }
            if (discovery.attachment?.session?.key != session.key) return@withLock
            client.reconnect(session)
            stateLock.withLock {
                if (clients[session.key] === client) runs.value = runs.value - session.key + client.runs.value
            }
        }
}
