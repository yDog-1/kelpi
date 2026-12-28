package jp.ydog.kelpi.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import jp.ydog.kelpi.R
import jp.ydog.kelpi.history.HistoryCursor
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.HistoryEntry
import jp.ydog.kelpi.history.HistoryRole
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.history.LiveHistoryWindow
import jp.ydog.kelpi.session.LiveSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filter

@Composable
internal fun LiveTranscript(
    session: LiveSession,
    selectionEpoch: Long,
    phase: Phase,
    load: suspend (HistoryCursor?, HistoryDirection) -> LiveHistoryResult,
    modifier: Modifier = Modifier,
    footer: @Composable (hasHistory: Boolean) -> Unit,
) {
    var window by remember { mutableStateOf<LiveHistoryWindow?>(null) }
    var notice by remember { mutableStateOf(R.string.history_loading) }
    var requested by remember { mutableIntStateOf(0) }
    var served by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var readingOlder by remember { mutableStateOf(false) }
    var verified by remember { mutableStateOf(false) }
    val activeTurn = phase is Phase.Receiving || phase == Phase.Awaiting || phase == Phase.Sending
    LaunchedEffect(session.leaf, activeTurn, requested, retry) {
        try {
            var current = window
            // First reconcile the tail (including a changed branch), then page backward.
            var page = load(current?.cursor(HistoryDirection.Newer), HistoryDirection.Newer)
            if (page == LiveHistoryResult.Changed && current != null) {
                window = null
                current = null
                served = requested
                notice = R.string.history_branch_changed
                page = load(null, HistoryDirection.Newer)
            }
            while (page is LiveHistoryResult.Page) {
                verified = true
                current = current?.merge(page, HistoryDirection.Newer)
                    ?: LiveHistoryWindow(page.epoch, page.leaf, page.entries, page.older)
                window = current
                if (!page.newer) break
                page = load(current.cursor(HistoryDirection.Newer), HistoryDirection.Newer)
            }
            when (page) {
                is LiveHistoryResult.Page -> {
                    notice = if (current?.entries.isNullOrEmpty()) R.string.history_empty else 0
                    if (requested != served && current?.older == true) {
                        readingOlder = true
                        val older = load(current.cursor(HistoryDirection.Older), HistoryDirection.Older)
                        if (older is LiveHistoryResult.Page) {
                            window = current.merge(older, HistoryDirection.Older)
                        } else {
                            window = null
                            notice =
                                if (older == LiveHistoryResult.Changed) R.string.history_branch_changed else R.string.history_unavailable
                        }
                    }
                }

                LiveHistoryResult.Changed -> {
                    window = null
                    notice = R.string.history_branch_changed
                }

                LiveHistoryResult.Unsupported -> {
                    window = null
                    verified = false
                    notice = R.string.history_unsupported
                }

                LiveHistoryResult.Unavailable -> {
                    window = null
                    notice = R.string.history_unavailable
                }
            }
            served = requested
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            window = null
            notice = R.string.history_unavailable
            served = requested
        } finally {
            readingOlder = false
        }
    }
    val current = window
    key(selectionEpoch, current?.epoch ?: "no-history") {
        HistoryTranscript(
            entries = current?.entries.orEmpty(),
            hasOlder = current?.older == true,
            canLoadOlder = !readingOlder && requested == served,
            onOlder = { if (requested == served && !readingOlder) requested++ },
            modifier = modifier,
            footer = {
                Column {
                    footer(verified)
                    if (notice != 0) Text(stringResource(notice))
                    if (notice == R.string.history_unavailable || notice == R.string.history_branch_changed) {
                        TextButton(onClick = { retry++ }) { Text(stringResource(R.string.history_retry)) }
                    }
                }
            },
        )
    }
}

@Composable
internal fun HistoryTranscript(
    entries: List<HistoryEntry>,
    hasOlder: Boolean,
    canLoadOlder: Boolean,
    onOlder: () -> Unit,
    modifier: Modifier = Modifier,
    footer: (@Composable () -> Unit)? = null,
) {
    val state = rememberLazyListState()
    // The footer and newest messages are at the bottom. Stable entry keys keep the
    // reader on the same bubble both when prepending history and when a reply arrives.
    val shown = remember(entries) { entries.asReversed().filter { it.omitted || it.parts.isNotEmpty() } }
    LaunchedEffect(state, hasOlder, canLoadOlder, shown.size) {
        if (hasOlder && canLoadOlder) {
            snapshotFlow { state.isScrollInProgress && state.layoutInfo.visibleItemsInfo.any { it.key == "older" } }
                .filter { it }
                .collect { onOlder() }
        }
    }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        state = state,
        reverseLayout = true,
        verticalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.Bottom),
    ) {
        if (footer != null) item("footer") { footer() }
        items(shown, key = { "entry/${it.id}" }) { entry ->
            Column {
                for (part in entry.parts) {
                    val label =
                        when (part.role) {
                            HistoryRole.User -> R.string.history_user
                            HistoryRole.Assistant -> R.string.history_assistant
                            HistoryRole.ToolCall -> R.string.history_tool_call
                            HistoryRole.ToolResult -> R.string.history_tool_result
                        }
                    Text(
                        listOfNotNull(stringResource(label), part.tool).joinToString(" · "),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(part.text)
                }
                if (entry.omitted) Text(stringResource(R.string.history_omitted), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (hasOlder) {
            item("older") {
                TextButton(onClick = onOlder, enabled = canLoadOlder) {
                    Text(stringResource(if (canLoadOlder) R.string.history_older else R.string.history_loading))
                }
            }
        } else if (entries.isNotEmpty()) {
            item("start") { Text(stringResource(R.string.history_start), style = MaterialTheme.typography.labelMedium) }
        }
    }
}
