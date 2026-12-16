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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.R
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import jp.ydog.kelpi.transport.HostTrustFailure

@Composable
internal fun ChatScreen(
    controller: ChatController,
    enableReconnect: Boolean = false,
    onTerminal: ((TerminalTarget) -> Unit)? = null,
) {
    val state by controller.state.collectAsState()
    val option = state.option
    val chat = option?.chat
    val drafts = controller.drafts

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
        state.sessions.forEach { item ->
            TextButton(onClick = { controller.select(item.terminal.id) }) {
                Text(
                    if (option?.terminal?.id == item.terminal.id) {
                        stringResource(R.string.chat_selected_session, item.terminal.id.value)
                    } else {
                        item.terminal.id.value
                    },
                )
            }
        }
        if (option != null) {
            if (onTerminal != null) {
                TextButton(onClick = { onTerminal(option.terminal) }) { Text(stringResource(R.string.chat_open_terminal)) }
            }
            if (chat == null) {
                Text(stringResource(if (onTerminal == null) R.string.chat_unavailable else R.string.chat_terminal_only))
            } else {
                if (enableReconnect && state.canReconnect) {
                    Button(
                        enabled = !state.reconnecting,
                        onClick = { controller.reconnect(chat) },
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
                if (draftState?.error != null) {
                    Text(stringResource(R.string.draft_storage_failed))
                    TextButton(onClick = { drafts.retry(chat.session) }) { Text(stringResource(R.string.draft_storage_retry)) }
                }
                if (drafts.persistent && draftState != null && !draftState.loading && draftState.error == null) {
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
                    onValueChange = { if (it.length <= 65_536) drafts.edit(chat.session, it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.chat_message)) },
                )
                Button(
                    enabled = state.canSend,
                    onClick = { controller.send(chat) },
                ) { Text(stringResource(R.string.chat_send)) }
            }
        }
    }
}
