package jp.ydog.kelpi.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.R
import jp.ydog.kelpi.session.ChatSessionKey

@Composable
internal fun InboxScreen(
    rows: List<InboxRow>,
    agentName: (ChatSessionKey) -> String,
    onOpen: (ChatSessionKey) -> Unit,
    emptyState: InboxEmptyState,
    modifier: Modifier = Modifier,
    onTogglePin: ((ChatSessionKey) -> Unit)? = null,
    onMarkRead: ((ChatSessionKey) -> Unit)? = null,
) {
    val groups = rows.groupBy { if (it.pinned) R.string.inbox_pinned else it.status.label }
    val headings = listOf(R.string.inbox_pinned) + InboxStatus.entries.map { it.label }
    LazyColumn(modifier.fillMaxSize()) {
        item {
            Text(
                stringResource(R.string.inbox_title),
                modifier = Modifier.padding(16.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
            )
        }
        if (rows.isEmpty()) {
            item {
                Text(
                    stringResource(
                        when (emptyState) {
                            InboxEmptyState.ConfirmedEmpty -> R.string.inbox_empty
                            InboxEmptyState.Checking -> R.string.inbox_empty_checking
                            InboxEmptyState.Unavailable -> R.string.inbox_empty_unavailable
                        },
                    ),
                    Modifier.padding(16.dp),
                )
            }
        }
        for (heading in headings) {
            val group = groups[heading] ?: continue
            item {
                Text(
                    stringResource(heading),
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            items(group) { row ->
                InboxRowItem(row, agentName(row.agent), onOpen, onTogglePin, onMarkRead)
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }
    }
}

@Composable
private fun InboxRowItem(
    row: InboxRow,
    name: String,
    onOpen: (ChatSessionKey) -> Unit,
    onTogglePin: ((ChatSessionKey) -> Unit)?,
    onMarkRead: ((ChatSessionKey) -> Unit)?,
) {
    Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .clickable(role = Role.Button) { onOpen(row.agent) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Text(
                if (row.stale) stringResource(R.string.inbox_stale) else stringResource(row.status.label),
                style = MaterialTheme.typography.bodySmall,
            )
            if (row.unread) {
                Text(stringResource(R.string.inbox_unread), style = MaterialTheme.typography.labelMedium)
            }
        }
        if (onTogglePin != null && onMarkRead != null && !row.stale) {
            var expanded by remember(row.agent) { mutableStateOf(false) }
            Column {
                TextButton(onClick = { expanded = true }) { Text(stringResource(R.string.inbox_actions)) }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(if (row.pinned) R.string.inbox_unpin else R.string.inbox_pin)) },
                        onClick = {
                            expanded = false
                            onTogglePin(row.agent)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.inbox_mark_read)) },
                        enabled = row.unread,
                        onClick = {
                            expanded = false
                            onMarkRead(row.agent)
                        },
                    )
                }
            }
        }
    }
}

private val InboxStatus.label: Int
    get() =
        when (this) {
            InboxStatus.NeedsYou -> R.string.inbox_needs_you
            InboxStatus.Done -> R.string.inbox_done
            InboxStatus.Working -> R.string.inbox_working
            InboxStatus.Idle -> R.string.inbox_idle
            InboxStatus.Unknown -> R.string.inbox_unknown
        }
