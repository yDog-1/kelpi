package jp.ydog.kelpi.inbox

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
) {
    val groups = rows.groupBy { it.status }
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
        for (status in InboxStatus.entries) {
            val group = groups[status] ?: continue
            item {
                Text(
                    stringResource(status.label),
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            items(group) { row ->
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onOpen(row.agent) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(agentName(row.agent), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (row.stale) stringResource(R.string.inbox_stale) else stringResource(row.status.label),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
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
