package jp.ydog.kelpi.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import jp.ydog.kelpi.R
import jp.ydog.kelpi.history.HISTORY_PAGE_SIZE
import jp.ydog.kelpi.session.SAVED_HISTORY_QUERY_CHARS
import jp.ydog.kelpi.session.SavedHistoryFile
import jp.ydog.kelpi.session.SavedHistoryRoot
import jp.ydog.kelpi.session.SavedHistorySearchResult
import jp.ydog.kelpi.session.SavedPiHistory
import jp.ydog.kelpi.session.SavedTranscript
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun SavedHistoryScreen(
    source: SavedPiHistory,
    onBack: () -> Unit,
) {
    var path by remember(source) { mutableStateOf("") }
    var allowed by remember(source) { mutableStateOf<SavedHistoryRoot?>(null) }
    var selection by remember(source) { mutableStateOf<SavedHistoryFile?>(null) }

    fun back() {
        if (selection != null) selection = null else onBack()
    }
    BackHandler(onBack = ::back)
    Column(Modifier.fillMaxSize()) {
        TextButton(onClick = ::back) { Text(stringResource(R.string.history_back)) }
        Text(stringResource(R.string.history_read_only))
        val root = allowed
        val file = selection
        if (file != null && root != null) {
            key(root, file) { SavedTranscriptView(source, root, file, Modifier.weight(1f)) }
        } else {
            OutlinedTextField(
                value = path,
                onValueChange = {
                    if (it.length <= 1024) {
                        path = it
                        allowed = null
                    }
                },
                singleLine = true,
                label = { Text(stringResource(R.string.history_root)) },
                modifier = Modifier.fillMaxWidth(),
            )
            val valid = remember(path) { SavedHistoryRoot.parse(path) != null }
            TextButton(enabled = valid, onClick = { allowed = SavedHistoryRoot.parse(path) }) {
                Text(stringResource(R.string.history_allow))
            }
        }
        if (root != null) {
            key(source, root) {
                SavedHistoryDirectory(source, root, file == null, Modifier.weight(1f)) { entry ->
                    if (allowed === root && selection == null) selection = entry
                }
            }
        }
    }
}

private class HistorySearchRequest(
    val query: String,
)

@Composable
private fun SavedHistoryDirectory(
    source: SavedPiHistory,
    root: SavedHistoryRoot,
    visible: Boolean,
    modifier: Modifier,
    onSelect: (SavedHistoryFile) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var request by remember { mutableStateOf<HistorySearchRequest?>(null) }
    var result by remember { mutableStateOf<SavedHistorySearchResult?>(null) }
    var searching by remember { mutableStateOf(false) }
    val submitted = request
    LaunchedEffect(submitted) {
        if (submitted != null) {
            val found = readHistoryOrNull { source.search(root, submitted.query) }
            ensureActive()
            if (request === submitted) {
                result = found
                searching = false
            }
        }
    }
    if (!visible) return

    val focus = LocalFocusManager.current
    Column(modifier) {
        OutlinedTextField(
            value = query,
            onValueChange = {
                if (it.length <= SAVED_HISTORY_QUERY_CHARS) {
                    query = it
                    request = null
                    result = null
                }
            },
            singleLine = true,
            label = { Text(stringResource(R.string.history_search_query)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Row {
            TextButton(
                enabled = query.isNotBlank() && (submitted == null || !searching),
                onClick = {
                    focus.clearFocus()
                    result = null
                    searching = true
                    request = HistorySearchRequest(query.trim())
                },
            ) { Text(stringResource(R.string.history_search)) }
            if (submitted != null) {
                TextButton(onClick = {
                    request = null
                    result = null
                }) {
                    Text(stringResource(if (searching) R.string.history_search_cancel else R.string.history_search_clear))
                }
            }
        }
        val found = result
        when {
            submitted != null && searching -> {
                Text(stringResource(R.string.history_search_running))
            }

            submitted != null && found == null -> {
                Text(stringResource(R.string.history_saved_unavailable))
            }

            submitted != null && found != null -> {
                SavedHistoryHits(found) { hit ->
                    if (request === submitted && result === found) onSelect(hit)
                }
            }

            else -> {
                // Browse afresh on return from the viewer or search. Search results keep their own revisions above.
                SavedHistoryBrowse(source, root) { entry ->
                    if (request == null) onSelect(entry)
                }
            }
        }
    }
}

@Composable
private fun SavedHistoryBrowse(
    source: SavedPiHistory,
    root: SavedHistoryRoot,
    onSelect: (SavedHistoryFile) -> Unit,
) {
    var files by remember { mutableStateOf<List<SavedHistoryFile>?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(source, root) {
        files = readHistoryOrNull { source.list(root) }
        loading = false
    }
    val listed = files
    when {
        loading -> {
            Text(stringResource(R.string.history_loading))
        }

        listed == null -> {
            Text(stringResource(R.string.history_saved_unavailable))
        }

        listed.isEmpty() -> {
            Text(stringResource(R.string.history_no_saved))
        }

        else -> {
            LazyColumn {
                items(listed, key = { it.name }) { entry ->
                    TextButton(onClick = { onSelect(entry) }) { Text(entry.name) }
                }
            }
        }
    }
}

@Composable
private fun SavedHistoryHits(
    result: SavedHistorySearchResult,
    onSelect: (SavedHistoryFile) -> Unit,
) {
    if (result.directoryUnavailable) {
        Text(stringResource(R.string.history_saved_unavailable))
        return
    }
    LazyColumn {
        if (result.partial) {
            item { Text(stringResource(R.string.history_search_partial)) }
        }
        if (result.skipped > 0 || result.ambiguous > 0) {
            item { Text(stringResource(R.string.history_search_skipped, result.skipped, result.ambiguous)) }
        }
        if (result.hits.isEmpty()) {
            item { Text(stringResource(R.string.history_search_no_matches)) }
        }
        items(result.hits, key = { it.file.name }) { hit ->
            TextButton(onClick = { onSelect(hit.file) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth()) {
                    Text(hit.file.name)
                    Text(hit.excerpt)
                }
            }
        }
    }
}

@Composable
private fun SavedTranscriptView(
    source: SavedPiHistory,
    root: SavedHistoryRoot,
    file: SavedHistoryFile,
    modifier: Modifier,
) {
    var transcript by remember { mutableStateOf<SavedTranscript?>(null) }
    var loading by remember { mutableStateOf(true) }
    var shown by remember { mutableIntStateOf(HISTORY_PAGE_SIZE) }
    LaunchedEffect(source, root, file) {
        transcript = readHistoryOrNull { source.load(root, file) }
        loading = false
    }
    Text(file.name, modifier = Modifier.fillMaxWidth())
    when (val result = transcript) {
        is SavedTranscript.RetainedPath -> {
            Text(stringResource(R.string.history_saved_position_unknown))
            if (result.entries.isEmpty()) {
                Text(stringResource(R.string.history_empty))
            } else {
                val entries = remember(result, shown) { result.entries.takeLast(shown) }
                HistoryTranscript(
                    entries = entries,
                    hasOlder = shown < result.entries.size,
                    canLoadOlder = true,
                    onOlder = { shown = (shown + HISTORY_PAGE_SIZE).coerceAtMost(result.entries.size) },
                    modifier = modifier,
                    startLabel = R.string.history_saved_start,
                )
            }
        }

        SavedTranscript.Ambiguous -> {
            Text(stringResource(R.string.history_saved_ambiguous))
        }

        null -> {
            Text(stringResource(if (loading) R.string.history_loading else R.string.history_saved_unavailable))
        }
    }
}

private suspend fun <T> readHistoryOrNull(read: suspend () -> T?): T? =
    try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
