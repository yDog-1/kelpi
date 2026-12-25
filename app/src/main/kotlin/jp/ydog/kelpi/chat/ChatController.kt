package jp.ydog.kelpi.chat

import jp.ydog.kelpi.persistence.DRAFT_MAX_LENGTH
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.DraftState
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatSessionKey
import jp.ydog.kelpi.session.LayoutState
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.PiTurnCheckpoints
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TextCompleteness
import jp.ydog.kelpi.session.hasPaneMembership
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
        set(value) {
            field = value
            turns.retainSettled { key, _ -> key in value }
        }

    fun discardUnownedReplies() {
        turns.retainSettled { key, request -> attempts[key]?.request == request }
    }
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
) {
    private data class SelectedTerminal(
        val id: TerminalId,
        val chat: ChatSessionKey?,
    ) {
        fun matches(option: SessionOption): Boolean =
            id == option.terminal.id && (chat == null || option.chat == null || chat == option.chat.key)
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
        ): Local {
            val chat = option?.chat?.key?.takeUnless { scope == SpaceScope.Flat }
            val terminal = option?.let { SelectedTerminal(it.terminal.id, chat) }
            if (scope == selectedScope && terminal == selected) return this
            return copy(selected = terminal, selectedScope = scope, selectionEpoch = selectionEpoch + 1)
        }

        fun selectedOption(group: BrowserGroup?): SessionOption? =
            selected?.let { terminal -> group?.sessions?.firstOrNull(terminal::matches) }
    }

    private var pendingSelection = recovery?.selection
    private val local = MutableStateFlow(Local(attempts = restoreAttempts()))

    private fun restoreAttempts(): Map<ChatSessionKey, Attempt> {
        val checkpoint = recovery ?: return emptyMap()
        return checkpoint.attempts
            .mapNotNull { (key, attempt) ->
                val run = checkpoint.turns[key]?.run?.takeIf { it.matches(attempt) } ?: return@mapNotNull null
                val phase = if (run is ChatRun.Settled || attempt.phase == Phase.Awaiting) Phase.Awaiting else Phase.Unknown
                key to attempt.copy(phase = phase)
            }.toMap()
    }

    private fun isEvictable(
        attempt: Attempt,
        run: ChatRun?,
    ): Boolean {
        val phase = phaseFor(attempt.session, attempt, run)
        val checkpoint = recovery?.turns?.get(attempt.session.key)?.run
        return phase is Phase.Settled || phase is Phase.Rejected ||
            (phase != Phase.Sending && checkpoint is ChatRun.Settled && checkpoint.matches(attempt))
    }

    private fun updateAttempts(attempts: Map<ChatSessionKey, Attempt>) {
        recovery?.attempts = attempts
        local.value = local.value.copy(attempts = attempts)
    }

    private fun navigate(
        scope: SpaceScope,
        option: SessionOption? = null,
    ) {
        pendingSelection = null
        recovery?.selection = option?.chat?.let { ChatRecovery.Selection(scope, it.key) }
        local.value = local.value.navigate(scope, option)
    }

    val state =
        combine(
            local,
            combine(client.sessions, client.layout, ::Pair),
            client.runs,
            drafts.drafts,
            trust,
        ) { _, _, _, _, _ -> currentView() }.stateIn(scope, SharingStarted.Eagerly, currentView())

    init {
        scope.launch {
            state
                .map { it.option?.chat?.session }
                .distinctUntilChanged()
                .collect { it?.let(drafts::load) }
        }
        for ((key, attempt) in local.value.attempts) {
            val turn = recovery?.turns?.get(key) ?: continue
            if (turn.run !is ChatRun.Settled || !turn.draftPending) continue
            scope.launch {
                client.runs.first { it[key] == turn.run }
                val session = attempt.session.session
                drafts.load(session)
                drafts.drafts.first { it[session]?.let { draft -> !draft.loading && draft.error == null } == true }
                clearDraft(attempt)
            }
        }
    }

    fun select(terminal: TerminalId) {
        val flat = currentView().groups.first()
        val option = flat.sessions.firstOrNull { it.terminal.id == terminal } ?: return
        navigate(flat.scope, option)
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
        val completed = attempts.filter { (key, attempt) -> isEvictable(attempt, client.runs.value[key]) }.keys
        completed.take((attempts.size - MAX_RETAINED_ATTEMPTS).coerceAtLeast(0)).forEach(attempts::remove)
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
        return view(selection, sessions, groups, option, layout, client.runs.value, drafts.drafts.value, trust.value)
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
                local.attempts.any { (key, attempt) -> isEvictable(attempt, runs[key]) }
        val draft = drafts[chat?.session]
        val submittedDraftPending =
            selectedAttempt != null && phase is Phase.Settled &&
                recovery?.turns?.get(selectedAttempt.session.key)?.let { it.run.matches(selectedAttempt) && it.draftPending } == true &&
                draft?.revision == selectedAttempt.draft.revision && draft.text == selectedAttempt.draft.text
        val membershipUnverified =
            chat != null && local.selectedScope is SpaceScope.Space &&
                (!layout.current || layout.snapshot?.hasPaneMembership(local.selectedScope.id, chat.terminal.id.value) != true)
        return ChatViewState(
            sessions = sessions,
            phases = phases,
            groups = groups,
            selectedScope = local.selectedScope,
            selectionEpoch = local.selectionEpoch,
            option = option,
            draft = draft?.let { DraftView(it.text, it.status(draftsPersistent = this.drafts.persistent)) },
            phase = phase,
            canSend =
                chat != null && !membershipUnverified && trustFailure == null && !reconnecting && available && hasCapacity &&
                    draft != null && !draft.loading && draft.error == null && draft.text.isNotBlank() && !submittedDraftPending &&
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
    val phases: Map<ChatSessionKey, Phase>,
    val groups: List<BrowserGroup>,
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
            Phase.Receiving(run.text.value)
        }

        is ChatRun.Settled -> {
            Phase.Settled(run.text.value, run.completeness)
        }

        is ChatRun.Interrupted -> {
            if (attempt.phase == Phase.Unknown && run.text.value.isEmpty()) Phase.Unknown else Phase.Interrupted(run.text.value)
        }
    }
}

internal fun canReconnect(
    session: LiveSession?,
    attempt: Attempt?,
    run: ChatRun?,
): Boolean =
    run is ChatRun.Interrupted &&
        attempt != null && session?.key == attempt.session.key && run.matches(attempt) &&
        (attempt.phase == Phase.Unknown || attempt.phase == Phase.Awaiting)
