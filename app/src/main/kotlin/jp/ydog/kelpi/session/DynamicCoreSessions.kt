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
import jp.ydog.kelpi.chat.paneMap
import jp.ydog.kelpi.history.HistoryCursor
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.pi.PiAttachment
import jp.ydog.kelpi.pi.PiBridgeHost
import jp.ydog.kelpi.pi.PiHistoryEvidence
import jp.ydog.kelpi.pi.PiSessionClient
import jp.ydog.kelpi.pi.discoverPiAttachment
import jp.ydog.kelpi.pi.submitPiImage
import jp.ydog.kelpi.pi.supportsImage
import jp.ydog.kelpi.terminal.TerminalImage
import jp.ydog.kelpi.terminal.TerminalImageResult
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import java.util.concurrent.atomic.AtomicLong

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
    private val bridgeHost = PiBridgeHost(openSocket)
    private val stateLock = Mutex()
    private val targetActions = mutableMapOf<TerminalTarget, TargetAction>()
    private val probeLimit = Semaphore(3) // Reserve one of the SDK's four SSH open slots for foreground actions.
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
    private var verifiedChats = emptyMap<TerminalTarget, VerifiedChat>()
    private val clients = mutableMapOf<ChatSessionKey, PiSessionClient>()
    private val collectors = mutableMapOf<ChatSessionKey, Job>()
    private var positive = emptyMap<TerminalTarget, PositiveDiscovery>()
    private var generation = 0L

    // Request-start order, independent of the refresh generation used to publish whole snapshots.
    private val readOrder = AtomicLong()
    private var latestOrdinaryRoster = 0L
    private var snapshotGeneration = 0L
    private var workingTargets = emptySet<TerminalTarget>()
    private var layoutGeneration = 0L
    private var lastLayoutDocument: JsonElement? = null

    private class TargetAction {
        val mutex = Mutex()

        @Volatile
        var verification: Verification? = null
    }

    private class Verification(
        val lease: VerifiedChat,
        previousCandidates: Candidates?,
    ) {
        // The old sample can identify a duplicate but never authorizes Send.
        @Volatile
        var candidate: Candidates? = previousCandidates

        private var finished = false
        private var deferred = false

        @Synchronized
        fun defer(): Boolean {
            if (finished) return false
            deferred = true
            return true
        }

        @Synchronized
        fun finish(): Boolean {
            finished = true
            return deferred
        }
    }

    private class VerifiedChat(
        val session: LiveSession,
        var evidence: Evidence,
    )

    private data class Binding(
        val candidate: Candidates,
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

    private data class Roster(
        val terminals: List<Terminal>,
        val startedAt: Long,
    )

    private data class CoreRead(
        val candidate: Candidates,
        val startedAt: Long,
    )

    private data class CoreEvidence(
        val rosterStartedAt: Long,
        val gets: Map<TerminalTarget, Long>,
    ) {
        fun floorFor(target: TerminalTarget): Long = gets[target] ?: rosterStartedAt
    }

    private data class Evidence(
        val core: CoreEvidence,
        val sockets: Map<Int, Long>,
    )

    private data class SocketRead(
        val attempt: Attempt,
        val startedAt: Long?,
    )

    private sealed interface Attempt {
        data class Attached(
            val attachment: PiAttachment,
        ) : Attempt

        data object Absent : Attempt

        data object Unverified : Attempt

        data object Invalid : Attempt

        data object TimedOut : Attempt

        data object Deferred : Attempt
    }

    private data class Discovery(
        val candidate: Candidates,
        val attachment: PiAttachment?,
        val reason: ChatUnavailableReason?,
        val evidence: Evidence? = null,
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
                        withTimeoutOrNull(5_000) { client.refreshRequested.receive() }
                    }
                }
            }
        }

        private suspend fun liveTerminals(core: HerdrSession): List<Terminal> =
            TerminalListRpc.list(core).terminals.filter { it.state == "live" }

        private fun List<Terminal>.targets(): List<TerminalTarget> = map { TerminalTarget(TerminalId(it.address)) }.distinct()
    }

    private suspend fun roster(): Roster {
        val startedAt = readOrder.incrementAndGet()
        return Roster(liveTerminals(core), startedAt)
    }

    private suspend fun sample(
        targets: List<TerminalTarget>,
        background: Boolean = false,
    ): List<CoreRead> =
        coroutineScope {
            targets
                .map { target ->
                    async {
                        readCandidate(target).also { read ->
                            if (background) stateLock.withLock { observeBackgroundRead(read) }
                        }
                    }
                }.awaitAll()
        }

    private fun observeBackgroundRead(read: CoreRead) {
        val candidate = read.candidate
        val target = candidate.target
        val known = verifiedChats[target]
        val reservation = targetActions[target]?.verification
        if (known != null && read.startedAt >= known.evidence.core.floorFor(target)) {
            val reason =
                when {
                    candidate.reason == ChatUnavailableReason.VERIFICATION_UNAVAILABLE -> candidate.reason

                    reservation?.lease !== known -> null

                    candidate.reason != null -> candidate.reason

                    known.session.process.pid !in candidate.pids -> ChatUnavailableReason.INVALID_BINDING

                    bindings[target]?.candidate?.let { it != candidate } == true ||
                        reservation.candidate?.let { it != candidate } == true -> ChatUnavailableReason.VERIFICATION_UNAVAILABLE

                    else -> null
                }
            if (reason != null) revokeVerification(known, reason)
        }
        // A new peer observation can contradict the reserved target even if the refresh's own
        // read of that target was older. Compare it with the verification's read of this peer.
        for ((other, action) in targetActions) {
            if (other == target) continue
            val pending = action.verification ?: continue
            val peerFloor =
                pending.lease.evidence.core
                    .floorFor(target)
            if (read.startedAt >= peerFloor && pending.candidate?.pids?.any { it in candidate.pids } == true) {
                revokeVerification(pending.lease, ChatUnavailableReason.AMBIGUOUS)
            }
        }
    }

    private fun revokeVerification(
        lease: VerifiedChat,
        reason: ChatUnavailableReason,
    ) {
        val target = lease.session.terminal
        if (verifiedChats[target] !== lease || inventoryFreshness.value != InventoryFreshness.CURRENT) return
        positive = positive - target
        publishCatalog(
            sessions.value.map { option ->
                if (option.terminal != target) {
                    option
                } else {
                    option.copy(
                        chat = null,
                        chatUnavailableReason = reason,
                        piActivity = null,
                        unverifiedChatKey = lease.session.key.takeIf { reason == ChatUnavailableReason.VERIFICATION_UNAVAILABLE },
                    )
                }
            },
        )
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
        coreEvidence: CoreEvidence,
        background: Boolean = false,
    ): Discovery? =
        coroutineScope {
            if (candidate.sharesPidWith(all)) return@coroutineScope Discovery(candidate, null, ChatUnavailableReason.AMBIGUOUS)
            val knownLease = if (background) stateLock.withLock { verifiedChats[candidate.target] } else null
            val attempts =
                candidate.pids
                    .map { pid ->
                        async {
                            var opened = false
                            var startedAt: Long? = null
                            val attempt =
                                try {
                                    val probe: suspend () -> Attempt = {
                                        startedAt = readOrder.incrementAndGet()
                                        val socket = bridgeHost.openSocket(pid).also { opened = true }
                                        var reading = false
                                        val attachment =
                                            try {
                                                withTimeoutOrNull(2_000) {
                                                    discoverPiAttachment(
                                                        candidate.target,
                                                        requireProductionIdentity = true,
                                                        host = bridgeHost,
                                                    ) {
                                                        reading = true
                                                        socket
                                                    }
                                                }
                                            } finally {
                                                if (!reading) socket.close()
                                            }
                                        when {
                                            attachment == null -> Attempt.TimedOut
                                            attachment.session.process.pid != pid -> Attempt.Invalid
                                            else -> Attempt.Attached(attachment)
                                        }
                                    }
                                    if (background) {
                                        probeLimit.withPermit {
                                            val duplicate =
                                                stateLock.withLock {
                                                    val verification = targetActions[candidate.target]?.verification
                                                    verification != null && verification.candidate == candidate &&
                                                        verifiedChats[candidate.target] === verification.lease && verification.defer()
                                                }
                                            if (duplicate) Attempt.Deferred else withTimeoutOrNull(10_000) { probe() } ?: Attempt.TimedOut
                                        }
                                    } else {
                                        probe()
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: HostTrustFailure) {
                                    throw failure
                                } catch (_: PiSocketAbsent) {
                                    if (opened) Attempt.Invalid else Attempt.Absent
                                } catch (_: Exception) {
                                    if (opened) Attempt.Invalid else Attempt.Unverified
                                }
                            val observation = startedAt
                            if (knownLease != null && observation != null) {
                                stateLock.withLock {
                                    val evidence = knownLease.evidence
                                    val currentCandidate = bindings[candidate.target]?.candidate
                                    if (observation >= (evidence.sockets[pid] ?: evidence.core.floorFor(candidate.target)) &&
                                        (
                                            candidate == currentCandidate ||
                                                coreEvidence.floorFor(candidate.target) >= evidence.core.floorFor(candidate.target)
                                        )
                                    ) {
                                        val reason =
                                            when (attempt) {
                                                Attempt.TimedOut, Attempt.Unverified -> {
                                                    ChatUnavailableReason.VERIFICATION_UNAVAILABLE
                                                }

                                                Attempt.Absent -> {
                                                    ChatUnavailableReason.VERIFICATION_UNAVAILABLE.takeIf {
                                                        knownLease.session.process.pid ==
                                                            pid
                                                    }
                                                }

                                                else -> {
                                                    identityMismatch(attempt, knownLease).takeIf {
                                                        targetActions[candidate.target]?.verification !=
                                                            null
                                                    }
                                                }
                                            }
                                        if (reason != null) revokeVerification(knownLease, reason)
                                    }
                                }
                            }
                            SocketRead(attempt, observation)
                        }
                    }.awaitAll()
            val outcomes = attempts.map { it.attempt }
            val attachments = outcomes.filterIsInstance<Attempt.Attached>().map { it.attachment }
            val deferred = Attempt.Deferred in outcomes
            val partialMismatch =
                knownLease?.takeIf { deferred }?.let { lease ->
                    outcomes.firstNotNullOfOrNull { identityMismatch(it, lease) }
                }
            val reason =
                when {
                    attachments.size > 1 -> ChatUnavailableReason.AMBIGUOUS
                    Attempt.Invalid in outcomes -> ChatUnavailableReason.INVALID_BINDING
                    outcomes.any { it is Attempt.TimedOut || it == Attempt.Unverified } -> ChatUnavailableReason.VERIFICATION_UNAVAILABLE
                    partialMismatch != null -> partialMismatch
                    deferred -> return@coroutineScope null
                    attachments.size == 1 -> null
                    else -> candidate.reason ?: ChatUnavailableReason.EXTENSION_OR_FORWARDING
                }
            val sockets =
                candidate.pids
                    .zip(attempts)
                    .mapNotNull { (pid, attempt) -> attempt.startedAt?.let { pid to it } }
                    .toMap()
            Discovery(candidate, if (reason == null) attachments.single() else null, reason, Evidence(coreEvidence, sockets))
        }

    private fun identityMismatch(
        attempt: Attempt,
        known: VerifiedChat,
    ): ChatUnavailableReason? =
        when (attempt) {
            Attempt.Invalid -> {
                ChatUnavailableReason.INVALID_BINDING
            }

            is Attempt.Attached -> {
                val observed = attempt.attachment.session
                when {
                    observed.key != known.session.key -> ChatUnavailableReason.INVALID_BINDING
                    observed != known.session -> ChatUnavailableReason.VERIFICATION_UNAVAILABLE
                    else -> null
                }
            }

            else -> {
                null
            }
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
                publishCatalog(targets.map { options[it] ?: SessionOption(it, null, ChatUnavailableReason.CHECKING) })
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
        sessions.value = sessions.value.map { it.copy(coreWorking = false, piActivity = null) }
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
        val roster =
            try {
                roster()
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
        val terminals = roster.terminals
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
                    if (!watchesInventory) {
                        inventoryFreshness.value = InventoryFreshness.CURRENT
                    }
                    sessions.value = sessions.value.map { it.copy(coreWorking = it.terminal in workingTargets) }
                }
                if (!watchesInventory && roster.startedAt > latestOrdinaryRoster) {
                    latestOrdinaryRoster = roster.startedAt
                    val listed = terminals.targets().toSet()
                    val removed =
                        targetActions.keys
                            .filter { target ->
                                val lease = targetActions[target]?.verification?.lease
                                lease != null && verifiedChats[target] === lease && target !in listed &&
                                    roster.startedAt >= lease.evidence.core.floorFor(target)
                            }.toSet()
                    if (removed.isNotEmpty()) {
                        bindings = bindings - removed
                        positive = positive - removed
                        publishCatalog(sessions.value.filterNot { it.terminal in removed })
                    }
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
        val reads = sample(targets, background = true)
        val candidates = reads.map { it.candidate }
        val evidence = CoreEvidence(roster.startedAt, reads.associate { it.candidate.target to it.startedAt })
        val cached =
            stateLock.withLock {
                if (version != generation) return
                val byTarget = candidates.associateBy { it.target }
                positive = positive.filter { (target, entry) -> byTarget[target] == entry.discovery.candidate }
                val now = nowMillis()
                positive.filter { (target, entry) ->
                    val age = now - entry.verifiedAt
                    val candidate = entry.discovery.candidate
                    val shared = candidate.sharesPidWith(candidates)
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
                        async { cached[candidate.target]?.discovery ?: discover(candidate, candidates, evidence, background = true) }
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
                    positive[target] !== entry || hasPendingRun(current) || current != entry.discovery.attachment?.session
                }
            ) {
                positive = positive - cached.keys
                return
            }
            positive =
                discoveries
                    .filterNotNull()
                    .mapNotNull { discovery ->
                        // The identity cache must not replay an earlier activity sample.
                        if (discovery.attachment == null || discovery.attachment.activity != null ||
                            hasPendingRun(discovery.attachment.session)
                        ) {
                            null
                        } else {
                            discovery.candidate.target to (cached[discovery.candidate.target] ?: PositiveDiscovery(discovery, verifiedAt))
                        }
                    }.toMap()
            val previous = sessions.value.associateBy { it.terminal }
            val next = mutableMapOf<TerminalTarget, Binding>()
            val options =
                candidates.zip(discoveries).mapNotNull { (candidate, discovery) ->
                    if (discovery == null) {
                        // Deferral is not evidence. Merge only the state still current under the lock.
                        bindings[candidate.target]?.let { next[candidate.target] = it }
                        return@mapNotNull previous[candidate.target]?.copy(piActivity = null)
                    }
                    val attachment = discovery.attachment
                    if (attachment != null) {
                        val key = attachment.session.key
                        val restored = (turns?.get(key) as? PiTurnCheckpoint.Interrupted)?.takeIf { key !in clients }
                        val binding = bindingFor(discovery, restored)
                        if (restored != null) {
                            clients[key] = binding.client
                            runs.value = runs.value + (key to restored.run)
                        }
                        next[discovery.candidate.target] = binding
                    }
                    sessionOption(discovery, previous[discovery.candidate.target])
                }
            val observed = discoveries.filterNotNull().associate { it.candidate.target to it.evidence }
            bindings = next
            publishCatalog(options) { target -> observed[target] }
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

    // A verified entry survives identical refreshes, but not a removal or a verification gap.
    private fun publishCatalog(
        options: List<SessionOption>,
        observedEvidence: (TerminalTarget) -> Evidence? = { null },
    ) {
        verifiedChats =
            buildMap {
                for (option in options) {
                    val session = option.chat ?: continue
                    val evidence = observedEvidence(option.terminal)
                    val previous = verifiedChats[option.terminal]?.takeIf { it.session == session }
                    val verified = previous ?: VerifiedChat(session, checkNotNull(evidence))
                    if (evidence != null) verified.evidence = evidence
                    put(option.terminal, verified)
                }
            }
        sessions.value = options
    }

    private fun sessionOption(
        discovery: Discovery,
        previous: SessionOption?,
    ): SessionOption =
        SessionOption(
            terminal = discovery.candidate.target,
            chat = discovery.attachment?.session,
            chatUnavailableReason = discovery.reason,
            coreWorking = discovery.candidate.target in workingTargets,
            piActivity = discovery.attachment?.activity,
            unverifiedChatKey =
                if (discovery.reason == ChatUnavailableReason.VERIFICATION_UNAVAILABLE) {
                    previous?.chat?.key ?: previous?.unverifiedChatKey
                } else {
                    null
                },
        )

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
        return Binding(discovery.candidate, attachment, client, foreground)
    }

    private suspend fun readCandidate(target: TerminalTarget): CoreRead {
        var startedAt = 0L
        val candidate =
            candidates(target) {
                startedAt = readOrder.incrementAndGet()
                TerminalGetRpc.get(core, target.id.value)
            }
        return CoreRead(candidate, startedAt)
    }

    private suspend fun candidates(
        target: TerminalTarget,
        read: suspend () -> Terminal,
    ): Candidates {
        if ('/' in target.id.value) return Candidates(target, emptySet(), ChatUnavailableReason.REMOTE_MACHINE)
        val record =
            try {
                withTimeoutOrNull(5_000) { read() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: HostTrustFailure) {
                throw failure
            } catch (_: Exception) {
                null
            }
        if (record == null) {
            return Candidates(target, emptySet(), ChatUnavailableReason.VERIFICATION_UNAVAILABLE, verified = false)
        }
        if (record.address != target.id.value) {
            return Candidates(target, emptySet(), ChatUnavailableReason.INVALID_BINDING, verified = false)
        }
        if (record.state != "live") return Candidates(target, emptySet(), ChatUnavailableReason.INVALID_BINDING)
        val pid = (record.pid as? OptionalNullable.Value)?.value?.takeIf { it <= Int.MAX_VALUE.toUInt() }?.toInt()
        val foreground = (record.foreground as? OptionalNullable.Value)?.value?.pid
        val pids = setOfNotNull(pid?.takeIf { it > 0 }, foreground?.takeIf { it > 0 })
        return Candidates(target, pids, if (pids.isEmpty()) ChatUnavailableReason.INVALID_BINDING else null, pid)
    }

    private suspend fun selected(
        target: TerminalTarget,
        verification: Verification? = null,
    ): Discovery? {
        val roster = withTimeoutOrNull(5_000) { roster() } ?: return null
        val reads = sample(roster.terminals.targets())
        val all = reads.map { it.candidate }
        val evidence = CoreEvidence(roster.startedAt, reads.associate { it.candidate.target to it.startedAt })
        val candidate = all.firstOrNull { it.target == target } ?: return null
        if (!candidate.verified) return Discovery(candidate, null, candidate.reason)
        val unverified = all.filterNot { it.verified }
        if (unverified.isEmpty()) {
            if (!candidate.sharesPidWith(all)) verification?.candidate = candidate
            return discover(candidate, all, evidence)
        }
        val reason =
            if (candidate.sharesPidWith(all) || unverified.any { it.reason != ChatUnavailableReason.VERIFICATION_UNAVAILABLE }) {
                ChatUnavailableReason.AMBIGUOUS
            } else {
                ChatUnavailableReason.VERIFICATION_UNAVAILABLE
            }
        return Discovery(candidate, null, reason)
    }

    private suspend fun revalidateForAction(discover: suspend () -> Discovery?): Discovery? =
        try {
            discover()
        } catch (failure: HostTrustFailure) {
            throw failure
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private fun Candidates.sharesPidWith(all: List<Candidates>): Boolean =
        pids.any { pid -> all.any { it.target != target && pid in it.pids } }

    // Invalidate any background result started before this action verified the socket candidates.
    private fun discardCachedProbe(target: TerminalTarget) {
        generation++
        positive = positive - target
    }

    private suspend fun targetAction(target: TerminalTarget): TargetAction =
        stateLock.withLock {
            targetActions.getOrPut(target) { TargetAction() }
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
    ): SendOutcome {
        val deadline = SendDeadline(nowMillis)
        val action = deadline.within { targetAction(session.terminal) } ?: return SendOutcome.NotAdmitted
        return deadline.withLock(action.mutex) {
            if (runs.value[session.key]?.let { it !is ChatRun.Settled } == true) {
                return@withLock SendOutcome.Rejected("run in progress or unconfirmed")
            }
            val (verification, layoutRevision) =
                deadline.withLock(stateLock) {
                    val current = verifiedChats[session.terminal]?.takeIf { it.session == session }
                    val reservation =
                        current?.let { lease ->
                            val candidate = bindings[session.terminal]?.takeIf { it.attachment.session == session }?.candidate
                            Verification(lease, candidate).also {
                                positive = positive - session.terminal
                                action.verification = it
                            }
                        }
                    if (reservation != null) generation++
                    reservation to watchedLayoutRevision
                } ?: return@withLock SendOutcome.NotAdmitted
            if (verification == null) return@withLock SendOutcome.Stale
            val verified = verification.lease
            var admitted = false
            var notAdmitted = false
            try {
                val discovery =
                    revalidateForAction { deadline.within { selected(session.terminal, verification) } }
                        ?: return@withLock if (deadline.remainingMillis <= 0) SendOutcome.NotAdmitted else SendOutcome.Stale
                val selectedBinding =
                    deadline.withLock(stateLock) {
                        if (!catalogAllowsSend(verified, spaceId, layoutRevision)) return@withLock null
                        discardCachedProbe(discovery.candidate.target)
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
                        val previous = sessions.value.firstOrNull { it.terminal == session.terminal }
                        val option = sessionOption(discovery, previous)
                        publishCatalog(sessions.value.map { if (it.terminal == session.terminal) option else it }) { target ->
                            discovery.evidence.takeIf { target == session.terminal }
                        }
                        binding
                    }
                if (selectedBinding == null && deadline.remainingMillis <= 0) return@withLock SendOutcome.NotAdmitted
                if (discovery.attachment?.session != session || selectedBinding == null) return@withLock SendOutcome.Stale
                val spaceVerified =
                    if (spaceId == null) true else deadline.within { verifySpaceMembership(spaceId, session.terminal) }
                if (spaceVerified == null) return@withLock SendOutcome.NotAdmitted
                if (!spaceVerified) {
                    deadline.withLock(stateLock) {
                        layoutGeneration++
                        if (watchesInventory) rejectedMembership = checkNotNull(spaceId) to session.terminal
                        layout.value = layout.value.copy(current = false)
                    }
                    return@withLock SendOutcome.Rejected(
                        "Space membership unverified. To send directly, select the agent in All terminals.",
                    )
                }
                val binding = selectedBinding
                val result =
                    binding.client.sendIf(
                        session,
                        request,
                        text,
                        deadline = deadline,
                        openForPrompt = { openSocketWithin(deadline.remainingMillis) { openSocket(session.process.pid) } },
                    ) { commit ->
                        val allowed =
                            deadline.withLock(stateLock) {
                                if (!catalogAllowsSend(verified, spaceId, layoutRevision)) return@withLock false
                                commit()
                                admitted = true
                                action.verification = null
                                if (verification.finish()) refreshRequested.trySend(Unit)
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
                                true
                            }
                        when (allowed) {
                            true -> null
                            false -> SendOutcome.Stale
                            null -> SendOutcome.NotAdmitted
                        }
                    }
                if (!admitted) {
                    notAdmitted = result == SendOutcome.NotAdmitted
                    return@withLock result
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
            } finally {
                if (!admitted) {
                    action.verification = null
                    if (verification.finish() || notAdmitted || deadline.remainingMillis <= 0 || !currentCoroutineContext().isActive) {
                        refreshRequested.trySend(Unit)
                    }
                }
            }
        } ?: SendOutcome.NotAdmitted
    }

    private fun catalogAllowsSend(
        verified: VerifiedChat,
        spaceId: String?,
        layoutRevision: Long,
    ): Boolean =
        verifiedChats[verified.session.terminal] === verified &&
            (!watchesInventory || spaceId == null || layoutRevision == watchedLayoutRevision)

    private fun imageRouteCurrent(route: ImageRoute): Boolean =
        !core.isClosed && inventoryFreshness.value == InventoryFreshness.CURRENT &&
            verifiedChats[route.session.terminal]?.session == route.session &&
            runs.value[route.session.key]?.let { it is ChatRun.Settled } != false &&
            (route.spaceId == null || layout.value.current)

    private suspend fun imageAttachment(route: ImageRoute): PiAttachment? =
        revalidateForAction { selected(route.session.terminal) }?.attachment?.takeIf { it.supportsImage(route.session) }

    private suspend fun verifyImageRoute(route: ImageRoute): Boolean {
        val space = route.spaceId ?: return route.pane == null
        val target = route.session.terminal
        val pane = route.pane ?: return verifySpaceMembership(space, target)
        return try {
            withTimeoutOrNull(5_000) {
                val terminal = TerminalGetRpc.get(core, target.id.value)
                if (terminal.address != target.id.value || terminal.state != "live") return@withTimeoutOrNull false
                val document = DocGetRpc.get(core, "herdr-app").value
                val snapshot = HerdrAppLayout.resolve(listOf(terminal), document)
                pane.space == space && pane.terminal == target.id &&
                    paneMap(snapshot, listOf(SessionOption(target, route.session))).any { it.route == pane }
            } == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: HostTrustFailure) {
            throw failure
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun supportsImage(route: ImageRoute): Boolean =
        withTimeoutOrNull(12_000) {
            stateLock.withLock { imageRouteCurrent(route) } && imageAttachment(route) != null && verifyImageRoute(route) &&
                stateLock.withLock { imageRouteCurrent(route) }
        } == true

    override suspend fun sendImage(
        route: ImageRoute,
        image: TerminalImage,
        caption: String,
        admit: () -> Boolean,
    ): TerminalImageResult {
        val deadline = SendDeadline(nowMillis)
        val target = route.session.terminal
        val action = deadline.within { targetAction(target) } ?: return TerminalImageResult.NotSent
        return deadline.withLock(action.mutex) action@{
            val revision =
                deadline.withLock(stateLock) { watchedLayoutRevision.takeIf { imageRouteCurrent(route) } }
                    ?: return@action TerminalImageResult.NotSent
            val attachment = deadline.within { imageAttachment(route) } ?: return@action TerminalImageResult.NotSent
            var claimed = false
            try {
                submitPiImage(
                    attachment,
                    image,
                    caption,
                    open = { openSocketWithin(deadline.remainingMillis) { openSocket(route.session.process.pid) } },
                ) {
                    // Check the exact pane again after prepare, before any private bytes leave the app.
                    if (deadline.within { verifyImageRoute(route) } != true) return@submitPiImage false
                    deadline.withLock(stateLock) {
                        if (!imageRouteCurrent(route) || (route.spaceId != null && revision != watchedLayoutRevision)) {
                            return@withLock false
                        }
                        admit().also { claimed = it }
                    } == true
                }
            } finally {
                if (claimed) refreshRequested.trySend(Unit)
            }
        } ?: TerminalImageResult.NotSent
    }

    override suspend fun history(
        session: LiveSession,
        cursor: HistoryCursor?,
        direction: HistoryDirection,
    ): LiveHistoryResult =
        probeLimit.withPermit {
            fun current() = !core.isClosed && sessions.value.any { it.chat?.key == session.key }
            if (!current()) return@withPermit LiveHistoryResult.Changed
            val attachment = stateLock.withLock { bindings[session.terminal]?.attachment }
            val result = PiHistoryEvidence.read(bridgeHost, session, cursor, direction, attachment).result
            // Refresh can rebuild the prompt client on every leaf advance. History is
            // bound to the process/session key and bridge cursor, not that write client.
            if (current()) result else LiveHistoryResult.Changed
        }

    override suspend fun reconnect(session: LiveSession) =
        targetAction(session.terminal).mutex.withLock {
            stateLock.withLock {
                generation++
                positive = positive - session.terminal
            }
            val client = stateLock.withLock { clients[session.key] } ?: return@withLock
            if (runs.value[session.key] !is ChatRun.Interrupted) return@withLock
            val discovery =
                revalidateForAction { withTimeoutOrNull(10_000) { selected(session.terminal) } } ?: return@withLock
            stateLock.withLock { discardCachedProbe(discovery.candidate.target) }
            if (discovery.attachment?.session?.key != session.key) return@withLock
            client.reconnect(session)
            stateLock.withLock {
                if (clients[session.key] === client) runs.value = runs.value - session.key + client.runs.value
            }
        }
}
