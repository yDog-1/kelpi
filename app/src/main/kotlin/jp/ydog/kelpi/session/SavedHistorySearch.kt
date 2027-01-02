package jp.ydog.kelpi.session

import jp.ydog.kelpi.history.HistoryReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal const val SAVED_HISTORY_QUERY_CHARS = 96
internal const val SAVED_HISTORY_SEARCH_FILES = 32
internal const val SAVED_HISTORY_SEARCH_HITS = 12
internal const val SAVED_HISTORY_SEARCH_BYTES = 8 * 1024 * 1024
internal const val SAVED_HISTORY_SEARCH_MILLIS = 12_000L

internal data class SavedHistoryHit(
    val file: SavedHistoryFile,
    val excerpt: String,
)

internal data class SavedHistorySearchResult(
    val hits: List<SavedHistoryHit>,
    val partial: Boolean,
    val directoryUnavailable: Boolean,
    val skipped: Int,
    val ambiguous: Int,
    val bytesRead: Int,
)

/** Search only material the existing viewer can display, never an inferred branch or session ID. */
internal suspend fun searchSavedHistory(
    query: String,
    list: suspend ((Int) -> Unit) -> List<SavedHistoryFile>?,
    timeoutMillis: Long = SAVED_HISTORY_SEARCH_MILLIS,
    load: suspend (SavedHistoryFile, Int, (Int) -> Unit) -> SavedTranscript?,
): SavedHistorySearchResult {
    require(query.isNotBlank() && query.length <= SAVED_HISTORY_QUERY_CHARS)
    val hits = mutableListOf<SavedHistoryHit>()
    var listed = false
    var partial = false
    var skipped = 0
    var ambiguous = 0
    var bytesRead = 0
    var fileBytes = 0
    val completed =
        withTimeoutOrNull(timeoutMillis) {
            val files = searchReadOrNull { list { bytesRead += it } } ?: return@withTimeoutOrNull false
            listed = true
            partial = files.size > SAVED_HISTORY_SEARCH_FILES
            for (file in files.take(SAVED_HISTORY_SEARCH_FILES)) {
                currentCoroutineContext().ensureActive()
                if (hits.size == SAVED_HISTORY_SEARCH_HITS) {
                    partial = true
                    break
                }
                val size = file.sizeBytes
                if (size == null || size !in 1..HistoryReader.MAX_FILE_BYTES.toLong()) {
                    skipped++
                    continue
                }
                if (size > SAVED_HISTORY_SEARCH_BYTES - fileBytes) {
                    skipped++
                    continue
                }
                val transcript =
                    searchReadOrNull {
                        load(file, size.toInt()) {
                            fileBytes += it
                            bytesRead += it
                        }
                    }
                when (transcript) {
                    null -> skipped++
                    SavedTranscript.Ambiguous -> ambiguous++
                    is SavedTranscript.RetainedPath -> transcript.findExcerpt(query)?.let { hits += SavedHistoryHit(file, it) }
                }
            }
            true
        }
    currentCoroutineContext().ensureActive()
    return SavedHistorySearchResult(
        hits.toList(),
        partial || completed != true || skipped > 0 || ambiguous > 0,
        !listed,
        skipped,
        ambiguous,
        bytesRead,
    )
}

private suspend fun <T> searchReadOrNull(read: suspend () -> T?): T? =
    try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

private suspend fun SavedTranscript.RetainedPath.findExcerpt(query: String): String? {
    val context = currentCoroutineContext()
    for (entry in entries) {
        context.ensureActive()
        for (part in entry.parts) {
            val text = part.text
            // Overlap chunks so a match across a chunk boundary is not lost.
            for (start in text.indices step 4096) {
                context.ensureActive()
                val end = minOf(text.length, start + 4096 + query.length - 1)
                val at = text.substring(start, end).indexOf(query, ignoreCase = true)
                if (at >= 0) return text.excerpt(start + at, query.length)
            }
        }
    }
    return null
}

private fun String.excerpt(
    match: Int,
    matchLength: Int,
): String {
    var start = (match - 30).coerceAtLeast(0)
    var end = (match + matchLength + 30).coerceAtMost(length)
    if (start > 0 && this[start].isLowSurrogate()) start--
    if (end < length && this[end].isLowSurrogate()) end++
    return buildString {
        if (start > 0) append('…')
        for (i in start until end) {
            val ch = this@excerpt[i]
            append(if (ch.isISOControl() || ch.isWhitespace() || ch.category == CharCategory.FORMAT) ' ' else ch)
        }
        if (end < this@excerpt.length) append('…')
    }
}
