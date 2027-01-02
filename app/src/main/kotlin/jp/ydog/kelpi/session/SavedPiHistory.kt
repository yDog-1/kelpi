package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.kelpi.history.HistoryEntry
import jp.ydog.kelpi.history.HistoryReader
import jp.ydog.kelpi.history.historyEntry
import jp.ydog.kelpi.history.historyString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.io.ByteArrayOutputStream
import java.util.UUID

internal class SavedHistoryRoot private constructor(
    val path: String,
) {
    companion object {
        fun parse(path: String): SavedHistoryRoot? = path.takeIf(::validHistoryRoot)?.let(::SavedHistoryRoot)
    }
}

private fun validHistoryRoot(path: String): Boolean =
    path.length in 1..1024 &&
        path.split('/').let { segments ->
            segments.size <= 32 && segments.all { it.isNotEmpty() && it != "." && it != ".." && it.none(Char::isISOControl) }
        }

private fun validHistoryName(name: String): Boolean =
    name.length in 6..255 && name.endsWith(".jsonl") && '/' !in name && name.none(Char::isISOControl)

@ConsistentCopyVisibility
internal data class SavedHistoryFile private constructor(
    val name: String,
    val revision: String,
    private val listedUnder: SavedHistoryRoot?,
    private val listedBy: Any?,
) {
    constructor(name: String, revision: String) : this(name, revision, null, null)

    fun wasListedBy(
        root: SavedHistoryRoot,
        connection: Any,
    ): Boolean = listedUnder === root && listedBy === connection

    companion object {
        fun listed(
            name: String,
            revision: String,
            root: SavedHistoryRoot,
            connection: Any,
        ): SavedHistoryFile = SavedHistoryFile(name, revision, root, connection)
    }

    // The remote reader checks this exact revision (including st_size) before and after its read.
    val sizeBytes: Long? get() =
        revision
            .split(':')
            .takeIf { it.size == 5 }
            ?.get(2)
            ?.toLongOrNull()
}

internal sealed interface SavedTranscript {
    data object Ambiguous : SavedTranscript

    data class RetainedPath(
        val entries: List<HistoryEntry>,
    ) : SavedTranscript
}

internal fun decodeSavedTranscript(
    bytes: ByteArray,
    checkpoint: () -> Unit = {},
): SavedTranscript {
    val (_, records) = HistoryReader.decodeHistoryRecords(bytes, checkpoint)
    if (!hasUnambiguousSavedPath(records, checkpoint)) return SavedTranscript.Ambiguous
    return SavedTranscript.RetainedPath(
        records.map {
            checkpoint()
            historyEntry(it)
        },
    )
}

private fun hasUnambiguousSavedPath(
    records: List<JsonObject>,
    checkpoint: () -> Unit,
): Boolean {
    val seen = mutableSetOf<String>()
    val leaves = mutableSetOf<String>()
    for (entry in records) {
        checkpoint()
        val id = requireNotNull(entry.historyString("id")).also { require(it.length in 1..1024) }
        val parent = if (entry["parentId"] == JsonNull) null else requireNotNull(entry.historyString("parentId"))
        require(parent == null || parent in seen)
        require(seen.add(id))
        leaves.remove(parent)
        leaves.add(id)
    }
    // V3 stores the graph, not the last active position. Even a single chain
    // may end beyond the point Pi navigated back to without writing another entry.
    // A linear file can be read as a retained path, not as the last active branch.
    return leaves.size <= 1
}

/** Transient input plus provenance, not authority to stage or launch a session. */
internal sealed interface PreparedSavedHistory {
    val hostId: UUID
    val root: SavedHistoryRoot
    val file: SavedHistoryFile

    fun copyBytes(): ByteArray
}

private class ExactSavedHistory(
    override val hostId: UUID,
    override val root: SavedHistoryRoot,
    override val file: SavedHistoryFile,
    private val bytes: ByteArray,
) : PreparedSavedHistory {
    override fun copyBytes(): ByteArray = bytes.copyOf()
}

/** One connection's pinned SSH opener. These operations never start Pi or open a terminal. */
internal class SavedPiHistory(
    private val hostId: UUID,
    private val checkConnection: () -> Unit,
    private val exitedSuccessfully: suspend (ByteStreamTransport) -> Boolean = { (it as? SshExecTransport)?.awaitExit() == 0 },
    private val open: suspend (ForegroundConnection.Command.SavedHistory) -> ByteStreamTransport,
) {
    private val connection = Any()

    fun continuation(
        readyScope: CoroutineScope,
        open: suspend (ForegroundConnection.Command.Continuation) -> ByteStreamTransport,
    ): SavedHistoryStaging = SavedHistoryStaging(hostId, connection, readyScope, checkConnection, exitedSuccessfully, open)

    suspend fun list(root: SavedHistoryRoot): List<SavedHistoryFile>? = list(root) {}

    private suspend fun list(
        root: SavedHistoryRoot,
        onBytes: (Int) -> Unit,
    ): List<SavedHistoryFile>? =
        read(root, null, 256 * 1024, onBytes)?.let { bytes ->
            val list = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as JsonArray
            check(list.size <= 512)
            list
                .map {
                    val entry = it as JsonObject
                    val name = requireNotNull(entry.historyString("name")).also { check(validHistoryName(it)) }
                    val revision = requireNotNull(entry.historyString("revision")).also { check(validRevision(it)) }
                    SavedHistoryFile.listed(name, revision, root, connection)
                }.also { files -> check(files.map { it.name }.distinct().size == files.size) }
        }

    suspend fun load(
        root: SavedHistoryRoot,
        file: SavedHistoryFile,
    ): SavedTranscript? =
        withContext(Dispatchers.Default) {
            readTranscript(root, file, HistoryReader.MAX_FILE_BYTES) {}.also { checkConnection() }
        }

    suspend fun prepareContinuation(
        root: SavedHistoryRoot,
        file: SavedHistoryFile,
    ): PreparedSavedHistory? {
        require(file.wasListedBy(root, connection))
        val expectedSize = requireNotNull(file.sizeBytes)
        require(expectedSize in 1..HistoryReader.MAX_FILE_BYTES.toLong())
        val snapshot =
            withContext(Dispatchers.Default) {
                val bytes = read(root, file, expectedSize.toInt()) {} ?: return@withContext null
                check(bytes.size.toLong() == expectedSize)
                val context = currentCoroutineContext()
                val (_, records) = HistoryReader.decodeHistoryRecords(bytes, context::ensureActive, strictJson = true)
                require(records.isNotEmpty() && hasUnambiguousSavedPath(records, context::ensureActive))
                for (record in records) {
                    context.ensureActive()
                    // Keep the #255 continuation envelope allowlist separate from the permissive viewer.
                    require(
                        when (record.historyString("type")) {
                            "message" -> record["message"] is JsonObject
                            "session_info" -> record.historyString("name") != null
                            "thinking_level_change" -> record.historyString("thinkingLevel") != null
                            else -> false
                        },
                    )
                }
                ExactSavedHistory(hostId, root, file, bytes)
            }
        currentCoroutineContext().ensureActive()
        checkConnection()
        return snapshot
    }

    suspend fun search(
        root: SavedHistoryRoot,
        query: String,
    ): SavedHistorySearchResult =
        withContext(Dispatchers.Default) {
            searchSavedHistory(
                query,
                list = { onBytes -> list(root, onBytes) },
                load = { file, size, onBytes -> readTranscript(root, file, size, onBytes) },
            ).also { checkConnection() }
        }

    private suspend fun readTranscript(
        root: SavedHistoryRoot,
        file: SavedHistoryFile,
        limit: Int,
        onBytes: (Int) -> Unit,
    ): SavedTranscript? {
        val context = currentCoroutineContext()
        return read(root, file, limit, onBytes)?.let { decodeSavedTranscript(it, context::ensureActive) }
    }

    private suspend fun read(
        root: SavedHistoryRoot,
        file: SavedHistoryFile?,
        limit: Int,
        onBytes: (Int) -> Unit,
    ): ByteArray? =
        withTimeoutOrNull(15_000) {
            checkConnection()
            val transport = open(ForegroundConnection.Command.SavedHistory(root, file))
            try {
                val buffer = ByteArray(8192)
                val output = ByteArrayOutputStream()
                while (true) {
                    val count = transport.read(buffer, 0, buffer.size)
                    if (count == -1) break
                    check(count in 1..buffer.size)
                    onBytes(count)
                    check(output.size() + count <= limit)
                    output.write(buffer, 0, count)
                }
                check(exitedSuccessfully(transport))
                checkConnection()
                output.toByteArray()
            } finally {
                transport.close()
            }
        }
}

private fun validRevision(value: String): Boolean = value.matches(Regex("[0-9:]{9,128}"))

internal fun savedPiHistoryCommand(
    root: SavedHistoryRoot,
    file: SavedHistoryFile?,
): List<String> {
    require(file == null || (validHistoryName(file.name) && validRevision(file.revision)))
    return listOf("python3", "-I", "-c", readSavedHistory, root.path) +
        if (file == null) emptyList() else listOf(file.name, file.revision)
}

// Use descriptor-relative lookups with no symlink traversal. Open nonblocking
// before fstat so replacing a listed file with a FIFO cannot hang the reader.
private val readSavedHistory =
    """
    import json, os, pwd, stat, sys

    LIMIT = 4 * 1024 * 1024

    def revision(info):
        return ':'.join(map(str, (info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns)))

    def regular(info):
        return stat.S_ISREG(info.st_mode) and info.st_nlink == 1

    def valid_name(name):
        return len(name) > 5 and name.endswith('.jsonl') and '/' not in name and name.isprintable()

    def run():
        home = pwd.getpwuid(os.geteuid()).pw_dir
        if not home.startswith('/'):
            raise ValueError()
        flags = os.O_DIRECTORY | os.O_NOFOLLOW | os.O_RDONLY
        directory = os.open('/', flags)
        try:
            for part in home[1:].split('/') + sys.argv[1].split('/'):
                if part in ('', '.', '..'):
                    raise ValueError()
                child = os.open(part, flags, dir_fd=directory)
                os.close(directory)
                directory = child
            if len(sys.argv) == 2:
                files = []
                with os.scandir(directory) as entries:
                    for count, entry in enumerate(entries, 1):
                        if count > 512:
                            raise ValueError()
                        if not valid_name(entry.name):
                            continue
                        info = entry.stat(follow_symlinks=False)
                        if regular(info):
                            files.append(dict(name=entry.name, revision=revision(info)))
                sys.stdout.write(json.dumps(sorted(files, key=lambda f: f['name'], reverse=True)))
            else:
                name, expected = sys.argv[2:]
                if not valid_name(name):
                    raise ValueError()
                listed = os.stat(name, dir_fd=directory, follow_symlinks=False)
                if not regular(listed) or listed.st_size > LIMIT or revision(listed) != expected:
                    raise ValueError()
                fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=directory)
                with os.fdopen(fd, 'rb') as source:
                    info = os.fstat(source.fileno())
                    if not regular(info) or info.st_size > LIMIT or revision(info) != expected:
                        raise ValueError()
                    data = source.read(LIMIT + 1)
                    if len(data) != info.st_size or revision(os.fstat(source.fileno())) != expected:
                        raise ValueError()
                if revision(os.stat(name, dir_fd=directory, follow_symlinks=False)) != expected:
                    raise ValueError()
                sys.stdout.buffer.write(data)
        finally:
            os.close(directory)

    try:
        run()
    except (OSError, ValueError, KeyError, UnicodeError):
        sys.exit(1)
    """.trimIndent()
