package jp.ydog.kelpi.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.R
import jp.ydog.kelpi.history.HistoryCursor
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.session.ChatUnavailableReason
import jp.ydog.kelpi.session.InventoryFreshness
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import jp.ydog.kelpi.transport.HostTrustFailure

private val compactHistoryRoom = 28.dp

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
    showBrowser: Boolean,
    enableReconnect: Boolean,
    onTerminal: ((TerminalTarget) -> Unit)?,
    onPane: ((PaneRoute) -> Unit)?,
    onSelect: (BrowserGroup, SessionOption) -> Unit,
    onScope: (SpaceScope, BrowserGroup) -> Unit,
    onEdit: (String) -> Unit,
    onRetry: () -> Unit,
    onSend: () -> Unit,
    onReconnect: () -> Unit,
    loadHistory: (suspend (HistoryCursor?, HistoryDirection) -> LiveHistoryResult)?,
) {
    val option = state.option
    val draftState = state.draft
    val live = option?.chat

    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val compact = maxHeight < 240.dp
        val headerHeight = maxHeight * 0.30f
        Column(
            modifier = Modifier.padding(horizontal = 24.dp, vertical = if (compact) 8.dp else 24.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 12.dp),
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .then(
                            if (live != null) Modifier.heightIn(max = headerHeight) else Modifier.weight(1f, fill = false),
                        ).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.chat_title), style = MaterialTheme.typography.headlineMedium)
                when (state.trustFailure) {
                    HostTrustFailure.Reason.UNKNOWN -> Text(stringResource(R.string.chat_host_key_unknown))
                    HostTrustFailure.Reason.CHANGED -> Text(stringResource(R.string.chat_host_key_changed))
                    null -> Unit
                }
                if (showBrowser) {
                    ChatBrowser(state, onSelect, onScope, onPane)
                } else if (option != null) {
                    Text(option.terminal.id.value)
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

                                ChatUnavailableReason.INVALID_BINDING,
                                ChatUnavailableReason.VERIFICATION_UNAVAILABLE,
                                -> R.string.chat_binding_invalid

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
                        if (state.membershipUnverified) {
                            Text(stringResource(R.string.chat_space_membership_unverified, stringResource(R.string.chat_all_terminals)))
                        }
                    }
                }
            }
            if (live != null) {
                if (loadHistory != null && state.trustFailure == null) {
                    key(live.key, state.selectionEpoch) {
                        LiveTranscript(live, state.selectionEpoch, state.phase, loadHistory, Modifier.weight(1f)) { hasHistory ->
                            CurrentTurn(state.phase, state.trustFailure, hasHistory)
                        }
                    }
                } else {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        CurrentTurn(state.phase, state.trustFailure, false)
                    }
                }
                ChatComposer(draftState, state.canSend, onEdit, onSend, compact)
            }
        }
    }
}

@Composable
private fun CurrentTurn(
    phase: Phase,
    trustFailure: HostTrustFailure.Reason?,
    hasHistory: Boolean,
) {
    when (phase) {
        Phase.Idle -> {
            if (trustFailure == null) Text(stringResource(R.string.chat_idle))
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
            if (!hasHistory) Text(phase.text)
        }

        is Phase.Settled -> {
            Text(stringResource(R.string.chat_complete))
            if (!hasHistory) {
                Text(phase.text)
                when (phase.completeness) {
                    TextCompleteness.Complete -> Unit
                    TextCompleteness.Truncated -> Text(stringResource(R.string.chat_truncated))
                    TextCompleteness.Unknown -> Text(stringResource(R.string.chat_completeness_unknown))
                }
            }
        }
    }
}

@Composable
private fun ChatBrowser(
    state: ChatViewState,
    onSelect: (BrowserGroup, SessionOption) -> Unit,
    onScope: (SpaceScope, BrowserGroup) -> Unit,
    onPane: ((PaneRoute) -> Unit)?,
) {
    var mapExpanded by remember { mutableStateOf(false) }
    TextButton(onClick = { mapExpanded = !mapExpanded }) { Text(if (mapExpanded) "Hide pane map" else "Show pane map") }
    if (mapExpanded) {
        if (state.paneRows.isEmpty()) Text("No supported pane layout available")
        state.paneRows.forEach { row ->
            val label = listOf(row.space, row.tab, row.pane, row.description).filter { it.isNotBlank() }.joinToString(" / ")
            val route = row.route
            if (route != null && onPane != null) {
                TextButton(onClick = { onPane(route) }) { Text(label) }
            } else {
                Text(label)
            }
        }
    }
    Text(stringResource(R.string.chat_select_session))
    val inventoryWarning =
        when (state.inventoryFreshness) {
            InventoryFreshness.UNKNOWN -> R.string.chat_inventory_unknown
            InventoryFreshness.STALE -> R.string.chat_inventory_stale
            InventoryFreshness.CURRENT -> null
        }
    if (inventoryWarning != null) {
        Text(
            stringResource(inventoryWarning),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
        )
    }
    val group = state.groups.first { it.scope == state.selectedScope }
    var expanded by remember { mutableStateOf(false) }
    if (state.groups.size > 1) {
        val label = group.label()
        val description = stringResource(R.string.chat_space_selector, label)
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics { contentDescription = description },
        ) { Text(label) }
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
                    if (state.option?.terminal?.id == item.terminal.id) {
                        stringResource(R.string.chat_selected_session, item.terminal.id.value)
                    } else {
                        item.terminal.id.value
                    },
                )
                if (item.coreWorking) {
                    Text(stringResource(R.string.chat_core_working), style = MaterialTheme.typography.bodySmall)
                }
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
}

@Composable
private fun ChatComposer(
    draft: DraftView?,
    canSend: Boolean,
    onEdit: (String) -> Unit,
    onSend: () -> Unit,
    compact: Boolean,
) {
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            OutlinedTextField(
                value = draft?.text.orEmpty(),
                enabled = draft?.editable == true,
                onValueChange = onEdit,
                label = { Text(stringResource(R.string.chat_message)) },
                maxLines = if (compact) 2 else 3,
            )
            Button(enabled = canSend, onClick = onSend) { Text(stringResource(R.string.chat_send)) }
        },
    ) { (field, send), constraints ->
        val width = constraints.maxWidth
        val gap = 12.dp.roundToPx()
        val button = send.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val fieldWidth = if (compact) (width - gap - button.width).coerceAtLeast(0) else width
        val fieldHeight =
            if (compact) {
                (constraints.maxHeight - compactHistoryRoom.roundToPx()).coerceAtLeast(button.height)
            } else {
                (constraints.maxHeight - gap - button.height).coerceAtLeast(0)
            }
        val input = field.measure(Constraints(minWidth = fieldWidth, maxWidth = fieldWidth, maxHeight = fieldHeight))
        val height = if (compact) maxOf(input.height, button.height) else input.height + gap + button.height
        layout(width, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            if (compact) {
                input.placeRelative(0, (height - input.height) / 2)
                button.placeRelative(width - button.width, (height - button.height) / 2)
            } else {
                input.placeRelative(0, 0)
                button.placeRelative(0, input.height + gap)
            }
        }
    }
}
