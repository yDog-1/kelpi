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
import androidx.compose.material3.OutlinedTextField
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

@Composable
internal fun <K> InboxScreen(
    entries: List<InboxEntry<K>>,
    onOpen: (K) -> Unit,
    emptyState: InboxEmptyState,
    modifier: Modifier = Modifier,
    onTogglePin: ((K) -> Unit)? = null,
    onMarkRead: ((K) -> Unit)? = null,
    query: String = "",
    onSearch: ((String) -> Unit)? = null,
) {
    val matches = searchInbox(entries, query)
    val groups = matches.groupBy { if (it.row.pinned) R.string.inbox_pinned else it.row.status.label }
    val headings = listOf(R.string.inbox_pinned) + InboxStatus.entries.map { it.label }
    LazyColumn(modifier.fillMaxSize()) {
        item {
            Text(
                stringResource(R.string.inbox_title),
                modifier = Modifier.padding(16.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
            )
        }
        if (onSearch != null) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = onSearch,
                    label = { Text(stringResource(R.string.inbox_search)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
        }
        if (matches.isEmpty()) {
            item {
                Text(
                    stringResource(
                        when {
                            entries.isNotEmpty() -> R.string.inbox_no_matches
                            emptyState == InboxEmptyState.Unavailable -> R.string.inbox_empty_unavailable
                            emptyState == InboxEmptyState.Checking -> R.string.inbox_empty_checking
                            else -> R.string.inbox_empty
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
            items(group) { entry ->
                InboxRowItem(entry, onOpen, onTogglePin, onMarkRead)
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }
    }
}

@Composable
private fun <K> InboxRowItem(
    entry: InboxEntry<K>,
    onOpen: (K) -> Unit,
    onTogglePin: ((K) -> Unit)?,
    onMarkRead: ((K) -> Unit)?,
) {
    val row = entry.row
    Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .clickable(role = Role.Button) { onOpen(entry.key) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(entry.agentName, style = MaterialTheme.typography.bodyLarge)
            val context = listOfNotNull(entry.hostName) + entry.spaces
            if (context.isNotEmpty()) Text(context.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            Text(
                if (row.stale) stringResource(R.string.inbox_stale) else stringResource(row.status.label),
                style = MaterialTheme.typography.bodySmall,
            )
            if (row.unread) {
                Text(stringResource(R.string.inbox_unread), style = MaterialTheme.typography.labelMedium)
            }
        }
        if (onTogglePin != null && onMarkRead != null && !row.stale) {
            var expanded by remember(entry.key) { mutableStateOf(false) }
            Column {
                TextButton(onClick = { expanded = true }) { Text(stringResource(R.string.inbox_actions)) }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(if (row.pinned) R.string.inbox_unpin else R.string.inbox_pin)) },
                        onClick = {
                            expanded = false
                            onTogglePin(entry.key)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.inbox_mark_read)) },
                        enabled = row.unread,
                        onClick = {
                            expanded = false
                            onMarkRead(entry.key)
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
