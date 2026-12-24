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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.R
import jp.ydog.kelpi.session.ChatUnavailableReason
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import jp.ydog.kelpi.transport.HostTrustFailure

@Composable
private fun BrowserGroup.label(): String =
    when (scope) {
        SpaceScope.Flat -> stringResource(R.string.chat_all_terminals)
        SpaceScope.Unplaced -> stringResource(R.string.chat_unplaced_terminals)
        is SpaceScope.Space -> name
    }

@Composable
internal fun ChatScreen(
    state: ChatViewState,
    enableReconnect: Boolean,
    onTerminal: ((TerminalTarget) -> Unit)?,
    onSelect: (BrowserGroup, jp.ydog.kelpi.session.SessionOption) -> Unit,
    onScope: (SpaceScope, BrowserGroup) -> Unit,
    onEdit: (String) -> Unit,
    onRetry: () -> Unit,
    onSend: () -> Unit,
    onReconnect: () -> Unit,
) {
    val option = state.option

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
        when (state.trustFailure) {
            HostTrustFailure.Reason.UNKNOWN -> Text(stringResource(R.string.chat_host_key_unknown))
            HostTrustFailure.Reason.CHANGED -> Text(stringResource(R.string.chat_host_key_changed))
            null -> Unit
        }
        Text(stringResource(R.string.chat_select_session))
        val group = state.groups.first { it.scope == state.selectedScope }
        var expanded by remember { mutableStateOf(false) }
        if (state.groups.size > 1) {
            val label = group.label()
            val description = stringResource(R.string.chat_space_selector, label)
            TextButton(onClick = { expanded = true }, modifier = Modifier.semantics { contentDescription = description }) { Text(label) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                state.groups.forEach { candidate ->
                    DropdownMenuItem(
                        text = { Text(candidate.label()) },
                        modifier = Modifier.semantics { selected = candidate.scope == group.scope },
                        onClick = {
                            expanded = false
                            onScope(group.scope, candidate)
                        },
                    )
                }
            }
        }
        group.sessions.forEach { item ->
            val phase = item.chat?.let { state.phases[it.key] }
            TextButton(onClick = { onSelect(group, item) }) {
                Column {
                    Text(
                        if (option?.terminal?.id == item.terminal.id) {
                            stringResource(R.string.chat_selected_session, item.terminal.id.value)
                        } else {
                            item.terminal.id.value
                        },
                    )
                    val status =
                        when (phase) {
                            Phase.Sending -> R.string.chat_sending
                            Phase.Awaiting -> R.string.chat_awaiting
                            Phase.Unknown -> R.string.chat_unknown
                            is Phase.Rejected -> R.string.chat_failed
                            is Phase.Receiving -> R.string.chat_receiving
                            is Phase.Interrupted -> R.string.chat_interrupted
                            is Phase.Settled -> R.string.chat_complete
                            Phase.Idle, null -> null
                        }
                    if (status !=
                        null
                    ) {
                        Text(
                            stringResource(R.string.chat_local_activity, stringResource(status)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        if (option != null) {
            if (onTerminal != null) {
                TextButton(onClick = { onTerminal(option.terminal) }) { Text(stringResource(R.string.chat_open_terminal)) }
            }
            if (option.chat == null) {
                val message =
                    when (option.chatUnavailableReason) {
                        ChatUnavailableReason.CHECKING -> R.string.chat_checking_bridge
                        ChatUnavailableReason.EXTENSION_OR_FORWARDING -> R.string.chat_bridge_unreachable
                        ChatUnavailableReason.INVALID_BINDING -> R.string.chat_binding_invalid
                        ChatUnavailableReason.AMBIGUOUS -> R.string.chat_binding_ambiguous
                        ChatUnavailableReason.REMOTE_MACHINE -> R.string.chat_remote_machine
                        null -> if (onTerminal == null) R.string.chat_unavailable else R.string.chat_terminal_only
                    }
                Text(stringResource(message))
            } else {
                if (enableReconnect && state.canReconnect) {
                    Button(
                        enabled = !state.reconnecting,
                        onClick = onReconnect,
                    ) { Text(if (state.reconnecting) "Checking response…" else "Reconnect") }
                }
                when (val phase = state.phase) {
                    Phase.Idle -> {
                        if (state.trustFailure == null) Text(stringResource(R.string.chat_idle))
                    }

                    Phase.Sending -> {
                        Text(stringResource(R.string.chat_sending))
                    }

                    Phase.Awaiting -> {
                        Text(stringResource(R.string.chat_awaiting))
                    }

                    Phase.Unknown -> {
                        Text(stringResource(R.string.chat_unknown))
                    }

                    is Phase.Rejected -> {
                        Text(stringResource(R.string.chat_failed))
                        Text(phase.reason ?: stringResource(R.string.chat_stale))
                    }

                    is Phase.Receiving -> {
                        Text(stringResource(R.string.chat_receiving))
                        Text(phase.text)
                    }

                    is Phase.Interrupted -> {
                        Text(stringResource(R.string.chat_interrupted))
                        Text(phase.text)
                    }

                    is Phase.Settled -> {
                        Text(stringResource(R.string.chat_complete))
                        Text(phase.text)
                        when (phase.completeness) {
                            TextCompleteness.Complete -> Unit
                            TextCompleteness.Truncated -> Text(stringResource(R.string.chat_truncated))
                            TextCompleteness.Unknown -> Text(stringResource(R.string.chat_completeness_unknown))
                        }
                    }
                }
                val draftState = state.draft
                val draft = draftState?.text.orEmpty()
                when (draftState?.status) {
                    DraftStatus.Error -> {
                        Text(stringResource(R.string.draft_storage_failed))
                        TextButton(onClick = onRetry) { Text(stringResource(R.string.draft_storage_retry)) }
                    }

                    DraftStatus.Saved -> {
                        Text(stringResource(R.string.draft_saved))
                    }

                    DraftStatus.Saving -> {
                        Text(stringResource(R.string.draft_saving))
                    }

                    else -> {
                        Unit
                    }
                }
                OutlinedTextField(
                    value = draft,
                    enabled = draftState?.editable == true,
                    onValueChange = onEdit,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.chat_message)) },
                )
                if (state.membershipUnverified) {
                    Text(stringResource(R.string.chat_space_membership_unverified, stringResource(R.string.chat_all_terminals)))
                }
                Button(
                    enabled = state.canSend,
                    onClick = onSend,
                ) { Text(stringResource(R.string.chat_send)) }
            }
        }
    }
}
