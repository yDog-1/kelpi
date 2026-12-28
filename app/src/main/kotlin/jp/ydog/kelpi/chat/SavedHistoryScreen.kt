package jp.ydog.kelpi.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.res.stringResource
import jp.ydog.kelpi.R
import jp.ydog.kelpi.history.HISTORY_PAGE_SIZE
import jp.ydog.kelpi.session.SavedHistoryFile
import jp.ydog.kelpi.session.SavedHistoryRoot
import jp.ydog.kelpi.session.SavedPiHistory
import jp.ydog.kelpi.session.SavedTranscript
import kotlinx.coroutines.CancellationException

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
            if (root != null) {
                key(root) {
                    var files by remember { mutableStateOf<List<SavedHistoryFile>?>(null) }
                    var loading by remember { mutableStateOf(true) }
                    LaunchedEffect(source, root) {
                        files = readHistoryOrNull { source.list(root) }
                        loading = false
                    }
                    when {
                        loading -> {
                            Text(stringResource(R.string.history_loading))
                        }

                        files == null -> {
                            Text(stringResource(R.string.history_saved_unavailable))
                        }

                        files.orEmpty().isEmpty() -> {
                            Text(stringResource(R.string.history_no_saved))
                        }

                        else -> {
                            LazyColumn(Modifier.weight(1f)) {
                                items(files.orEmpty(), key = { it.name }) { entry ->
                                    TextButton(onClick = { selection = entry }) { Text(entry.name) }
                                }
                            }
                        }
                    }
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
