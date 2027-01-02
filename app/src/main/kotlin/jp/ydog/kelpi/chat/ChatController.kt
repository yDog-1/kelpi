package jp.ydog.kelpi.chat

import jp.ydog.kelpi.history.HistoryCursor
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.inbox.InboxTracker
import jp.ydog.kelpi.persistence.DRAFT_MAX_LENGTH
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.DraftState
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatSessionKey
import jp.ydog.kelpi.session.ImageRoute
import jp.ydog.kelpi.session.InventoryFreshness
import jp.ydog.kelpi.session.LayoutState
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.PiTurnCheckpoint
import jp.ydog.kelpi.session.PiTurnCheckpoints
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SavedPiHistory
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalAttach
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TextCompleteness
import jp.ydog.kelpi.session.hasPaneMembership
import jp.ydog.kelpi.terminal.TerminalImageOffer
import jp.ydog.kelpi.terminal.TerminalImageResult
import jp.ydog.kelpi.terminal.TerminalImageTarget
import jp.ydog.kelpi.transport.HostTrustFailure
import jp.ydog.kelpi.transport.HostTrustState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

internal class ChatRecovery {
    data class Selection(
        val scope: SpaceScope,
        val key: ChatSessionKey,
    )

    val turns = PiTurnCheckpoints()
    var selection: Selection? = null
    var attempts = emptyMap<ChatSessionKey, Attempt>()
}

/**
 * Keep one controller per live client. Call it on the same main thread as [scope].
 * The client owner publishes pin rejections to [trust] before throwing [HostTrustFailure].
 */
internal class ChatController(
    private val client: SessionClient,
    private val drafts: DraftController,
    private val scope: CoroutineScope,
    private val trust: StateFlow<HostTrustState>,
    private val recovery: ChatRecovery? = null,
    val savedHistory: SavedPiHistory? = null,
    val inbox: InboxTracker? = null,
) {
    private data class SelectedTerminal(
        val id: TerminalId,
        val chat: ChatSessionKey?,
        val allowUnavailableChat: Boolean = true,
    ) {
        fun matches(option: SessionOption): Boolean =
            when {
                id != option.terminal.id -> false
                chat == null -> true
                option.chat != null -> chat == option.chat.key
                else -> allowUnavailableChat || chat == option.unverifiedChatKey
            }
    }

    private data class Local(
        val selected: SelectedTerminal? = null,
        val selectedScope: SpaceScope = SpaceScope.Flat,
        val selectionEpoch: Long = 0,
        val attempts: Map<ChatSessionKey, Attempt> = emptyMap(),
        val reconnecting: Set<ChatSessionKey> = emptySet(),
    ) {
        fun navigate(
            scope: SpaceScope,
            option: SessionOption? = null,
            exactAgent: ChatSessionKey? = null,
        ): Local {
            val chat = exactAgent ?: option?.chat?.key?.takeUnless { scope == SpaceScope.Flat }
            val terminal = option?.let { SelectedTerminal(it.terminal.id, chat, allowUnavailableChat = exactAgent == null) }
            if (scope == selectedScope && terminal == selected) return this
            return copy(selected = terminal, selectedScope = scope, selectionEpoch = selectionEpoch + 1)
        }

        fun selectedOption(group: BrowserGroup?): SessionOption? =
            selected?.let { terminal -> group?.sessions?.firstOrNull(terminal::matches) }
    }

    private var pendingSelection = recovery?.selection
    private val local = MutableStateFlow(Local(attempts = restoredAttempts()))

    private fun restoredAttempts(): Map<ChatSessionKey, Attempt> {
        val recovery = recovery ?: return emptyMap()
        return recovery.attempts
            .mapNotNull { (key, attempt) ->
                val turn = recovery.turns[key] ?: return@mapNotNull null
                if (turn.run.request != attempt.request) {
                    recovery.turns.forgetSettled(key, turn.run.request)
                    return@mapNotNull null
                }
                val phase =
                    when (turn) {
                        is PiTurnCheckpoint.Interrupted -> if (attempt.phase == Phase.Awaiting) Phase.Awaiting else Phase.Unknown
                        is PiTurnCheckpoint.Settled -> turn.run.settledPhase()
                    }
                key to attempt.copy(phase = phase)
            }.toMap()
    }

    private fun updateAttempts(attempts: Map<ChatSessionKey, Attempt>) {
        recovery?.attempts = attempts
        local.value = local.value.copy(attempts = attempts)
    }

    private fun navigate(
        scope: SpaceScope,
        option: SessionOption? = null,
        exactAgent: ChatSessionKey? = null,
    ) {
        pendingSelection = null
        recovery?.selection = option?.chat?.let { ChatRecovery.Selection(scope, it.key) }
        local.value = local.value.navigate(scope, option, exactAgent)
    }

    val state =
        combine(
            local,
            combine(client.sessions, client.layout, client.inventoryFreshness) { _, _, _ -> Unit },
            client.runs,
            drafts.drafts,
            trust,
        ) { _, _, _, _, _ -> currentView() }.stateIn(scope, SharingStarted.Eagerly, currentView())

    init {
        if (inbox != null) {
            scope.launch {
                state.collect { view ->
                    val freshness = if (view.trustFailure == null) view.inventoryFreshness else InventoryFreshness.STALE
                    inbox.update(view.sessions, freshness, view.phases)
                }
            }
        }
        val pendingDrafts =
            local.value.attempts
                .filter { (key, attempt) ->
                    attempt.phase is Phase.Settled && recovery?.turns?.get(key)?.draftHandled == false
                }.toMutableMap()
        if (pendingDrafts.isNotEmpty()) {
            scope.launch {
                client.sessions.first { sessions ->
                    sessions.forEach { option -> option.chat?.let { pendingDrafts.remove(it.key)?.let(::clearDraft) } }
                    pendingDrafts.isEmpty()
                }
            }
        }
        scope.launch {
            state
                .map { it.option?.chat?.session }
                .distinctUntilChanged()
                .collect { it?.let(drafts::load) }
        }
    }

    fun terminalAttachFor(
        destination: TerminalDestination,
        attach: TerminalAttach,
    ): TerminalAttach =
        when (destination) {
            is TerminalDestination.Direct -> {
                attach
            }

            is TerminalDestination.Pane -> {
                TerminalAttach { _, cols, rows ->
                    val layout = client.layout.value
                    if (!layout.current ||
                        client.inventoryFreshness.value != InventoryFreshness.CURRENT ||
                        paneMap(layout.snapshot, client.sessions.value).none { it.route == destination.route }
                    ) {
                        throw PaneUnavailable()
                    }
                    attach.open(destination.target, cols, rows)
                }
            }
        }

    fun terminalImageOffer(destination: TerminalDestination): TerminalImageOffer? {
        val view = currentView()
        val session = view.sessions.singleOrNull { it.terminal == destination.target }?.chat ?: return null
        val pane = (destination as? TerminalDestination.Pane)?.route
        if (pane == null && view.option?.chat != session) return null
        val space = pane?.space ?: (view.selectedScope as? SpaceScope.Space)?.id
        val route = ImageRoute(session, space, pane)

        fun current(): Boolean {
            if (!scope.isActive || trust.value.trustFailure != null || view.selectionEpoch != local.value.selectionEpoch ||
                client.inventoryFreshness.value != InventoryFreshness.CURRENT ||
                client.sessions.value
                    .singleOrNull { it.terminal == destination.target }
                    ?.chat != session
            ) {
                return false
            }
            val layout = client.layout.value
            return when {
                pane != null -> layout.current && paneMap(layout.snapshot, client.sessions.value).any { it.route == pane }
                space != null -> layout.current && layout.snapshot?.hasPaneMembership(space, destination.target.id.value) == true
                else -> true
            }
        }
        if (!current()) return null
        return TerminalImageOffer(::current, combine(state, client.layout) { _, _ -> current() }) {
            if (!current() || !client.supportsImage(route) || !current()) return@TerminalImageOffer null
            TerminalImageTarget { image, caption, admit ->
                if (!current()) {
                    TerminalImageResult.NotSent
                } else {
                    client.sendImage(route, image, caption) { current() && admit() }
                }
            }
        }
    }

    fun select(terminal: TerminalId) {
        val flat = currentView().groups.first()
        val option = flat.sessions.firstOrNull { it.terminal.id == terminal } ?: return
        navigate(flat.scope, option)
    }

    fun selectAgent(agent: ChatSessionKey): Boolean {
        val option = availableInboxAgent(agent) ?: return false
        navigate(SpaceScope.Flat, option, exactAgent = agent)
        return true
    }

    fun toggleInboxPin(agent: ChatSessionKey) {
        if (canEditInboxAgent(agent)) inbox?.togglePin(agent)
    }

    fun markInboxRead(agent: ChatSessionKey) {
        if (canEditInboxAgent(agent)) inbox?.markRead(agent)
    }

    private fun canEditInboxAgent(agent: ChatSessionKey): Boolean = availableInboxAgent(agent) != null

    private fun availableInboxAgent(agent: ChatSessionKey): SessionOption? {
        if (!scope.isActive || trust.value.trustFailure != null ||
            client.inventoryFreshness.value != InventoryFreshness.CURRENT
        ) {
            return null
        }
        return client.sessions.value.singleOrNull { it.chat?.key == agent }
    }

    fun selectScope(
        previous: SpaceScope,
        group: BrowserGroup,
        epoch: Long = local.value.selectionEpoch,
    ) {
        val view = currentView()
        if (view.selectionEpoch != epoch || view.selectedScope != previous || previous == group.scope) return
        if (view.groups.any { it.scope == group.scope }) navigate(group.scope)
    }

    fun select(
        group: BrowserGroup,
        option: SessionOption,
        epoch: Long = local.value.selectionEpoch,
    ) {
        val view = currentView()
        if (view.selectionEpoch != epoch || view.selectedScope != group.scope) return
        val visible = view.groups.first { it.scope == view.selectedScope }
        if (option in visible.sessions) navigate(visible.scope, option)
    }

    fun isSelection(
        epoch: Long,
        scope: SpaceScope,
        option: SessionOption?,
    ): Boolean {
        val view = currentView()
        return option != null && view.selectionEpoch == epoch && view.selectedScope == scope && view.option == option
    }

    suspend fun history(
        selectionEpoch: Long,
        session: LiveSession,
        cursor: HistoryCursor?,
        direction: HistoryDirection,
    ): LiveHistoryResult {
        fun selected() =
            currentView().let {
                it.selectionEpoch == selectionEpoch && it.option?.chat?.key == session.key && it.trustFailure == null
            }
        if (!selected()) return LiveHistoryResult.Changed
        return try {
            val result = client.history(session, cursor, direction)
            if (selected()) result else LiveHistoryResult.Changed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LiveHistoryResult.Unavailable
        }
    }

    fun editDraft(
        session: LiveSession,
        text: String,
    ): Boolean {
        if (text.length > DRAFT_MAX_LENGTH || !currentView().selectsDraftOf(session)) return false
        return drafts.edit(session.session, text)
    }

    fun retryDraft(session: LiveSession) {
        val view = currentView()
        if (view.selectsDraftOf(session) && view.draft?.status == DraftStatus.Error) drafts.retry(session.session)
    }

    fun send(session: LiveSession) {
        val view = currentView()
        if (!view.canSend || view.option?.chat != session) return
        val draft = checkNotNull(drafts.drafts.value[session.session])
        val key = session.key
        val previous = local.value.attempts[key]?.let { it.copy(phase = phaseFor(it.session, it, client.runs.value[key])) }
        val attempt = Attempt(session, RequestId(UUID.randomUUID().toString()), Phase.Sending, DraftSnapshot(draft.text, draft.revision))
        val attempts = local.value.attempts.toMutableMap()
        attempts.remove(key)
        attempts[key] = attempt
        // Retain every unresolved attempt, even when discovery briefly omits its session.
        val completed =
            attempts
                .filter { (k, a) ->
                    val phase = phaseFor(a.session, a, client.runs.value[k])
                    phase is Phase.Settled || phase is Phase.Rejected
                }.keys
        completed.take((attempts.size - MAX_RETAINED_ATTEMPTS).coerceAtLeast(0)).forEach { completedKey ->
            val removed = attempts.getValue(completedKey)
            attempts.remove(completedKey)
            recovery?.turns?.forgetSettled(completedKey, removed.request)
        }
        updateAttempts(attempts)
        scope.launch {
            val outcome =
                try {
                    when (val selectedScope = view.selectedScope) {
                        is SpaceScope.Space -> client.sendInSpace(selectedScope.id, attempt.session, attempt.request, attempt.draft.text)
                        SpaceScope.Flat, SpaceScope.Unplaced -> client.send(attempt.session, attempt.request, attempt.draft.text)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: HostTrustFailure) {
                    val attempts = local.value.attempts.toMutableMap()
                    if (previous == null) attempts.remove(key) else attempts[key] = previous
                    updateAttempts(attempts)
                    return@launch
                } catch (_: Exception) {
                    SendOutcome.Unknown
                }
            previous?.let { recovery?.turns?.forgetSettled(key, it.request) }
            val phase =
                when (outcome) {
                    SendOutcome.Accepted -> {
                        clearDraft(attempt)
                        Phase.Awaiting
                    }

                    SendOutcome.Unknown -> {
                        Phase.Unknown
                    }

                    SendOutcome.Stale -> {
                        Phase.Rejected(null)
                    }

                    SendOutcome.NotAdmitted -> {
                        Phase.Rejected("Prompt was not sent. Try again when the connection is ready.")
                    }

                    is SendOutcome.Rejected -> {
                        Phase.Rejected(outcome.reason)
                    }
                }
            updateAttempts(local.value.attempts + (key to attempt.copy(phase = phase)))
        }
    }

    fun reconnect(session: LiveSession) {
        val view = currentView()
        if (!view.canReconnect || view.reconnecting || view.option?.chat != session) return
        val key = session.key
        val attempt = checkNotNull(local.value.attempts[key])
        local.value = local.value.copy(reconnecting = local.value.reconnecting + key)
        scope.launch {
            try {
                client.reconnect(session)
                val run = client.runs.value[key]
                if (attempt.phase == Phase.Unknown && run is ChatRun.Settled && run.matches(attempt)) clearDraft(attempt)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: HostTrustFailure) {
                return@launch
            } finally {
                local.value = local.value.copy(reconnecting = local.value.reconnecting - key)
            }
        }
    }

    private fun clearDraft(attempt: Attempt) {
        drafts.clearIfUnchanged(attempt.session.session, attempt.draft.text, attempt.draft.revision)
        recovery?.turns?.draftHandled(attempt.session.key, attempt.request)
    }

    private fun currentView(): ChatViewState {
        val sessions = client.sessions.value
        val layout = client.layout.value
        val groups = browserGroups(layout.snapshot, sessions)
        val previous = restoreSelection(groups, local.value)
        val group = groups.firstOrNull { it.scope == previous.selectedScope }
        val option = previous.selectedOption(group)
        val selection =
            if (option == null || previous.selected?.chat == null) {
                previous.navigate(group?.scope ?: SpaceScope.Flat, option)
            } else {
                previous
            }
        local.value = selection
        return view(
            selection,
            sessions,
            groups,
            option,
            layout,
            client.inventoryFreshness.value,
            client.runs.value,
            drafts.drafts.value,
            trust.value,
        )
    }

    private fun restoreSelection(
        groups: List<BrowserGroup>,
        previous: Local,
    ): Local {
        val wanted = pendingSelection ?: return previous
        val group = groups.firstOrNull { it.scope == wanted.scope } ?: return previous
        val option = group.sessions.firstOrNull { it.chat?.key == wanted.key } ?: return previous
        pendingSelection = null
        return previous.navigate(group.scope, option).copy(selected = SelectedTerminal(option.terminal.id, wanted.key))
    }

    private fun view(
        local: Local,
        sessions: List<SessionOption>,
        groups: List<BrowserGroup>,
        option: SessionOption?,
        layout: LayoutState,
        inventoryFreshness: InventoryFreshness,
        runs: Map<ChatSessionKey, ChatRun>,
        drafts: Map<PiSessionId, DraftState>,
        trust: HostTrustState,
    ): ChatViewState {
        val trustFailure = trust.trustFailure
        val chat = option?.chat
        val selectedAttempt = chat?.let { local.attempts[it.key] }
        val run = chat?.let { runs[it.key] }
        val phases =
            sessions
                .mapNotNull { item ->
                    item.chat?.let { session ->
                        session.key to phaseFor(session, local.attempts[session.key], runs[session.key])
                    }
                }.toMap()
        val phase = phases[chat?.key] ?: Phase.Idle
        val available = phase == Phase.Idle || phase is Phase.Rejected || phase is Phase.Settled
        val reconnecting = chat != null && chat.key in local.reconnecting
        val hasCapacity =
            selectedAttempt != null || local.attempts.size < MAX_RETAINED_ATTEMPTS ||
                local.attempts.any { (key, attempt) ->
                    val stored = phaseFor(attempt.session, attempt, runs[key])
                    stored is Phase.Settled || stored is Phase.Rejected
                }
        val draft = drafts[chat?.session]
        val membershipUnverified =
            chat != null && local.selectedScope is SpaceScope.Space &&
                (!layout.current || layout.snapshot?.hasPaneMembership(local.selectedScope.id, chat.terminal.id.value) != true)
        return ChatViewState(
            sessions = sessions,
            inventoryFreshness = inventoryFreshness,
            phases = phases,
            groups = groups,
            paneRows = paneMap(layout.snapshot, sessions),
            selectedScope = local.selectedScope,
            selectionEpoch = local.selectionEpoch,
            option = option,
            draft = draft?.let { DraftView(it.text, it.status(draftsPersistent = this.drafts.persistent)) },
            phase = phase,
            canSend =
                chat != null && !membershipUnverified && trustFailure == null && !reconnecting && available && hasCapacity &&
                    draft != null && !draft.loading && draft.error == null && draft.text.isNotBlank() &&
                    (phase !is Phase.Settled || chat != selectedAttempt?.session),
            membershipUnverified = membershipUnverified,
            canReconnect = trustFailure == null && canReconnect(chat, selectedAttempt, run),
            reconnecting = reconnecting,
            trustFailure = trustFailure,
        )
    }
}

internal data class ChatViewState(
    val sessions: List<SessionOption>,
    val inventoryFreshness: InventoryFreshness,
    val phases: Map<ChatSessionKey, Phase>,
    val groups: List<BrowserGroup>,
    val paneRows: List<PaneMapRow>,
    val selectedScope: SpaceScope,
    val selectionEpoch: Long,
    val option: SessionOption?,
    val draft: DraftView?,
    val phase: Phase,
    val canSend: Boolean,
    val membershipUnverified: Boolean,
    val canReconnect: Boolean,
    val reconnecting: Boolean,
    val trustFailure: HostTrustFailure.Reason?,
)

internal data class DraftView(
    val text: String,
    val status: DraftStatus,
) {
    val editable: Boolean
        get() = status != DraftStatus.Loading && status != DraftStatus.Error
}

internal enum class DraftStatus {
    Loading,
    Ready,
    Saving,
    Saved,
    Error,
}

private fun DraftState.status(draftsPersistent: Boolean): DraftStatus =
    when {
        error != null -> DraftStatus.Error
        loading -> DraftStatus.Loading
        !draftsPersistent -> DraftStatus.Ready
        revision == savedRevision -> DraftStatus.Saved
        else -> DraftStatus.Saving
    }

internal sealed interface Phase {
    data object Idle : Phase

    data object Sending : Phase

    data object Awaiting : Phase

    data object Unknown : Phase

    data class Rejected(
        val reason: String?,
    ) : Phase

    data class Receiving(
        val text: String,
    ) : Phase

    data class Settled(
        val text: String,
        val completeness: TextCompleteness,
    ) : Phase

    data class Interrupted(
        val text: String,
    ) : Phase
}

internal data class Attempt(
    val session: LiveSession,
    val request: RequestId,
    val phase: Phase,
    val draft: DraftSnapshot,
)

internal data class DraftSnapshot(
    val text: String,
    val revision: Long,
)

private const val MAX_RETAINED_ATTEMPTS = 128

private fun ChatViewState.selectsDraftOf(session: LiveSession) = option?.chat?.key == session.key

private fun ChatRun.matches(attempt: Attempt) = session == attempt.session && request == attempt.request

internal fun phaseFor(
    session: LiveSession,
    attempt: Attempt?,
    run: ChatRun?,
): Phase {
    if (attempt == null || attempt.session.key != session.key) return Phase.Idle
    if (attempt.phase == Phase.Sending || attempt.phase is Phase.Rejected) return attempt.phase
    if (run == null || !run.matches(attempt)) return attempt.phase
    return when (run) {
        is ChatRun.Receiving -> {
            if (run.text.value.isEmpty()) Phase.Awaiting else Phase.Receiving(run.text.value)
        }

        is ChatRun.Settled -> {
            run.settledPhase()
        }

        is ChatRun.Interrupted -> {
            if (attempt.phase == Phase.Unknown && run.text.value.isEmpty()) Phase.Unknown else Phase.Interrupted(run.text.value)
        }
    }
}

private fun ChatRun.Settled.settledPhase() = Phase.Settled(text.value, completeness)

internal fun canReconnect(
    session: LiveSession?,
    attempt: Attempt?,
    run: ChatRun?,
): Boolean =
    run is ChatRun.Interrupted &&
        attempt != null && session?.key == attempt.session.key && run.matches(attempt) &&
        (attempt.phase == Phase.Unknown || attempt.phase == Phase.Awaiting)
