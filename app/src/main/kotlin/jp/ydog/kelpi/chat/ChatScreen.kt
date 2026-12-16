package jp.ydog.kelpi.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.R
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.persistence.draftIoDispatcher
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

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
    val draft: DraftSnapshot? = null,
    val reconnectRequested: Boolean = false,
)

internal data class DraftSnapshot(
    val text: String,
    val revision: Long,
)

private fun LiveSession.targetIdentity() = Triple(terminal, process, session)

internal fun phaseFor(
    session: LiveSession,
    attempt: Attempt?,
    run: ChatRun?,
): Phase {
    if (attempt == null || attempt.session.targetIdentity() != session.targetIdentity()) return Phase.Idle
    if (attempt.phase == Phase.Sending || attempt.phase is Phase.Rejected) return attempt.phase
    if (run?.session != attempt.session || run.request != attempt.request) return attempt.phase
    return when (run) {
        is ChatRun.Receiving -> Phase.Receiving(run.text.value)
        is ChatRun.Settled -> Phase.Settled(run.text.value, run.completeness)
        is ChatRun.Interrupted ->
            if (attempt.phase == Phase.Unknown && run.text.value.isEmpty()) Phase.Unknown else Phase.Interrupted(run.text.value)
    }
}

internal fun confirmedDraft(
    attempt: Attempt?,
    run: ChatRun?,
): DraftSnapshot? =
    if (attempt?.phase == Phase.Unknown && attempt.reconnectRequested && run is ChatRun.Settled &&
        run.session == attempt.session && run.request == attempt.request
    ) {
        attempt.draft
    } else {
        null
    }

internal fun canReconnect(
    session: LiveSession?,
    attempt: Attempt?,
    run: ChatRun?,
): Boolean =
    run is ChatRun.Interrupted &&
        attempt != null && session?.targetIdentity() == attempt.session.targetIdentity() &&
        attempt.session == run.session && attempt.request == run.request &&
        (attempt.phase == Phase.Unknown || attempt.phase == Phase.Awaiting)

@Composable
fun ChatScreen(
    client: SessionClient,
    onTerminal: (TerminalTarget) -> Unit,
) = ChatScreen(client, visible = true, canSend = true, onTerminal = onTerminal)

@Composable
internal fun ChatScreen(
    client: SessionClient,
    visible: Boolean,
    canSend: Boolean,
    enableReconnect: Boolean = false,
    draftController: DraftController? = null,
    onTerminal: (TerminalTarget) -> Unit,
) {
    val run by client.currentRun.collectAsState()
    var selected by remember(client) { mutableStateOf<TerminalId?>(null) }
    var attempt by remember(client) { mutableStateOf<Attempt?>(null) }
    var reconnecting by remember(client) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val controller = draftController ?: remember(client) { DraftController(InMemoryDraftPersistence(), scope, draftIoDispatcher) }
    LaunchedEffect(controller, attempt, run) {
        val current = attempt ?: return@LaunchedEffect
        confirmedDraft(current, run)?.let { controller.clearIfUnchanged(current.session.session, it.text, it.revision) }
    }
    if (!visible) return
    val sessions by client.sessions.collectAsState()
    val drafts by controller.drafts.collectAsState()
    val option = sessions.firstOrNull { it.terminal.id == selected }
    val chat = option?.chat
    LaunchedEffect(controller, chat?.session) { chat?.session?.let(controller::load) }
    val phase = if (chat == null) Phase.Idle else phaseFor(chat, attempt, run)
    val active = attempt?.let { phaseFor(it.session, it, run) }
    val busy = active == Phase.Sending || active == Phase.Awaiting || active is Phase.Receiving

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.chat_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.chat_select_session))
        sessions.forEach { item ->
            TextButton(onClick = { selected = item.terminal.id }) {
                Text(
                    if (selected == item.terminal.id) {
                        stringResource(R.string.chat_selected_session, item.terminal.id.value)
                    } else {
                        item.terminal.id.value
                    },
                )
            }
        }
        if (option != null) {
            TextButton(onClick = { onTerminal(option.terminal) }) { Text(stringResource(R.string.chat_open_terminal)) }
            if (chat == null) {
                Text(stringResource(R.string.chat_terminal_only))
            } else {
                if (enableReconnect && canReconnect(chat, attempt, run)) {
                    Button(enabled = !reconnecting, onClick = {
                        reconnecting = true
                        attempt = attempt?.copy(reconnectRequested = true)
                        scope.launch {
                            try {
                                client.reconnect()
                            } finally {
                                reconnecting = false
                            }
                        }
                    }) { Text(if (reconnecting) "Checking response…" else "Reconnect") }
                }
                when (val state = phase) {
                    Phase.Idle -> Text(stringResource(R.string.chat_idle))
                    Phase.Sending -> Text(stringResource(R.string.chat_sending))
                    Phase.Awaiting -> Text(stringResource(R.string.chat_awaiting))
                    Phase.Unknown -> Text(stringResource(R.string.chat_unknown))
                    is Phase.Rejected -> {
                        Text(stringResource(R.string.chat_failed))
                        Text(state.reason ?: stringResource(R.string.chat_stale))
                    }
                    is Phase.Receiving -> {
                        Text(stringResource(R.string.chat_receiving))
                        Text(state.text)
                    }
                    is Phase.Interrupted -> {
                        Text(stringResource(R.string.chat_interrupted))
                        Text(state.text)
                    }
                    is Phase.Settled -> {
                        Text(stringResource(R.string.chat_complete))
                        Text(state.text)
                        when (state.completeness) {
                            TextCompleteness.Complete -> Unit
                            TextCompleteness.Truncated -> Text(stringResource(R.string.chat_truncated))
                            TextCompleteness.Unknown -> Text(stringResource(R.string.chat_completeness_unknown))
                        }
                    }
                }
                val draftState = drafts[chat.session]
                val draft = draftState?.text.orEmpty()
                if (draftState?.error != null) {
                    Text(stringResource(R.string.draft_storage_failed))
                    TextButton(onClick = { controller.retry(chat.session) }) { Text(stringResource(R.string.draft_storage_retry)) }
                }
                if (controller.persistent && draftState != null && !draftState.loading && draftState.error == null) {
                    Text(
                        stringResource(
                            if (draftState.savedRevision ==
                                draftState.revision
                            ) {
                                R.string.draft_saved
                            } else {
                                R.string.draft_saving
                            },
                        ),
                    )
                }
                OutlinedTextField(
                    value = draft,
                    enabled = draftState != null && !draftState.loading && draftState.error == null,
                    onValueChange = { if (it.length <= 65_536) controller.edit(chat.session, it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.chat_message)) },
                )
                Button(
                    enabled =
                        canSend && draftState != null && !draftState.loading && draftState.error == null &&
                            draft.isNotBlank() && !busy && phase != Phase.Unknown &&
                            phase !is Phase.Interrupted && !reconnecting &&
                            (phase !is Phase.Settled || chat != attempt?.session),
                    onClick = {
                        val request = RequestId(UUID.randomUUID().toString())
                        val snapshot = DraftSnapshot(draft, draftState!!.revision)
                        attempt = Attempt(chat, request, Phase.Sending, snapshot)
                        scope.launch {
                            val outcome =
                                try {
                                    client.send(chat, request, draft)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    SendOutcome.Unknown
                                }
                            val next =
                                when (outcome) {
                                    SendOutcome.Accepted -> Phase.Awaiting
                                    SendOutcome.Unknown -> Phase.Unknown
                                    SendOutcome.Stale -> Phase.Rejected(null)
                                    is SendOutcome.Rejected -> Phase.Rejected(outcome.reason)
                                }
                            if (attempt?.request == request) {
                                if (outcome == SendOutcome.Accepted) {
                                    controller.clearIfUnchanged(chat.session, snapshot.text, snapshot.revision)
                                }
                                attempt = Attempt(chat, request, next, snapshot)
                            }
                        }
                    },
                ) { Text(stringResource(R.string.chat_send)) }
            }
        }
    }
}
