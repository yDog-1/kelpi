package jp.ydog.kelpi.history

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SecureDirectoryStream
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributeView

/** Identifies one retained file, not a process or a permission to resume it. */
data class ConversationId(
    val host: String,
    val root: Path,
    val file: String,
    val sessionId: String,
)

data class HistoryMessage(
    val role: String,
    val text: String,
)

data class Conversation(
    val id: ConversationId,
    val messages: List<HistoryMessage>,
)

data class HistoryResult(
    val conversations: List<Conversation>,
    val rejected: List<String>,
    val bytesRead: Long,
)

/** A bounded, read-only scan of direct JSONL children of explicitly configured roots. */
class HistoryReader internal constructor(
    private val host: String,
    private val base: TrustedHistoryBase,
    roots: List<String>,
) {
    private val roots: List<Path>

    init {
        require(host.isNotBlank() && roots.size in 1..16)
        this.roots = roots.map(::relativeRoot)
        require(this.roots.distinct().size == this.roots.size)
    }

    private fun relativeRoot(root: String): Path {
        val segments = root.split('/', limit = MAX_ROOT_DEPTH + 1)
        require(segments.size <= MAX_ROOT_DEPTH && segments.none { it.isEmpty() || it == "." || it == ".." })
        return base.path.fileSystem.getPath(root).also {
            require(it.root == null && it.nameCount == segments.size && it.toString() == root)
        }
    }

    fun browse(): HistoryResult {
        val conversations = mutableListOf<Conversation>()
        val rejected = mutableListOf<String>()
        var bytesRead = 0L
        for (relativeRoot in roots) {
            if (bytesRead > MAX_TOTAL_BYTES) break
            val root = base.path.resolve(relativeRoot)
            try {
                withRoot(relativeRoot) { dir ->
                    var count = 0
                    for (entry in dir) {
                        if (bytesRead > MAX_TOTAL_BYTES) break
                        if (++count > MAX_ENTRIES) {
                            rejected.add("$root: entry limit")
                            break
                        }
                        val relative = entry.fileName
                        val name = relative.toString()
                        if (!name.endsWith(".jsonl")) continue
                        try {
                            val attrs = dir.getFileAttributeView(relative, BasicFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
                            require(attrs.readAttributes().isRegularFile)
                            val bytes =
                                dir
                                    .newByteChannel(
                                        relative,
                                        setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS),
                                    ).use { channel ->
                                        val output = ByteArrayOutputStream()
                                        val buffer = ByteBuffer.allocate(8192)
                                        while (true) {
                                            val n = channel.read(buffer)
                                            if (n < 0) break
                                            if (n == 0) continue
                                            bytesRead += n
                                            require(bytesRead <= MAX_TOTAL_BYTES && output.size() + n <= MAX_FILE_BYTES)
                                            output.write(buffer.array(), 0, n)
                                            buffer.clear()
                                        }
                                        output.toByteArray()
                                    }
                            conversations.add(parse(root, name, bytes))
                        } catch (_: Exception) {
                            rejected.add("$root/$name: unreadable, malformed, or over limit")
                        }
                    }
                }
            } catch (_: Exception) {
                rejected.add("$root: unavailable or unsafe")
            }
        }
        return HistoryResult(conversations.sortedWith(compareBy({ it.id.root.toString() }, { it.id.file })), rejected, bytesRead)
    }

    fun search(query: String): HistoryResult {
        require(query.isNotBlank() && query.length <= 1024)
        val result = browse()
        return result.copy(
            conversations =
                result.conversations.filter { conversation ->
                    conversation.messages.any { it.text.contains(query, ignoreCase = true) }
                },
        )
    }

    private fun parse(
        root: Path,
        name: String,
        bytes: ByteArray,
    ): Conversation {
        val (id, records) = decodeHistoryRecords(bytes)
        val messages =
            records.mapNotNull { record ->
                if (record.string("type") != "message") return@mapNotNull null
                val message = record["message"] as? JsonObject ?: error("invalid message")
                val role = requireNotNull(message.string("role"))
                if (role != "user" && role != "assistant") return@mapNotNull null
                val content = message["content"]
                val body =
                    when (content) {
                        is JsonPrimitive -> {
                            if (content.isString) content.content else error("invalid content")
                        }

                        is JsonArray -> {
                            content
                                .mapNotNull { block ->
                                    val obj = block as? JsonObject ?: error("invalid block")
                                    if (obj.string("type") == "text") requireNotNull(obj.string("text")) else null
                                }.joinToString("\n")
                        }

                        else -> {
                            error("invalid content")
                        }
                    }
                HistoryMessage(role, body)
            }
        return Conversation(ConversationId(host, root, name, id), messages)
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    companion object {
        private const val MAX_ROOT_DEPTH = 32
        private const val MAX_ENTRIES = 4096
        private const val MAX_TOTAL_BYTES = 16L * 1024 * 1024
        internal const val MAX_FILE_BYTES = 4 * 1024 * 1024
        private const val MAX_LINE_CHARS = 1024 * 1024
        private const val MAX_RECORDS = 10000
        private val jsonNumber = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

        internal fun decodeHistoryRecords(
            bytes: ByteArray,
            checkpoint: () -> Unit = {},
            strictJson: Boolean = false,
        ): Pair<String, List<JsonObject>> {
            require(bytes.size <= MAX_FILE_BYTES)
            val text =
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            require(text.endsWith('\n'))
            val lines = text.dropLast(1).split('\n')
            require(lines.size <= MAX_RECORDS && lines.none { it.isBlank() || it.length > MAX_LINE_CHARS })
            val records =
                lines.map { line ->
                    checkpoint()
                    require(jsonIsUnambiguousAndBounded(line, strictJson))
                    (Json.parseToJsonElement(line) as JsonObject).also { require(!strictJson || hasOnlyJsonValues(it)) }
                }
            val header = records.first()
            require(header.historyString("type") == "session" && header["version"]?.toString() == "3")
            val id = requireNotNull(header.historyString("id")).also { require(it.isNotBlank() && it.length <= 1024) }
            val entries = records.drop(1)
            require(entries.none { it.historyString("type") == "session" })
            return id to entries
        }

        // Kotlin's JSON tree reader accepts arbitrary bare literals even in non-lenient mode.
        private fun hasOnlyJsonValues(element: JsonElement): Boolean =
            when (element) {
                is JsonObject -> {
                    element.values.all(::hasOnlyJsonValues)
                }

                is JsonArray -> {
                    element.all(::hasOnlyJsonValues)
                }

                is JsonPrimitive -> {
                    element.isString ||
                        when (val literal = element.content) {
                            "null", "true", "false" -> true
                            else -> jsonNumber.matches(literal)
                        }
                }
            }

        private fun jsonIsUnambiguousAndBounded(
            line: String,
            strictJson: Boolean,
        ): Boolean {
            val scopes = mutableListOf<MutableSet<String>?>()
            var i = 0
            while (i < line.length) {
                when (line[i]) {
                    '{', '[' -> {
                        scopes.add(if (line[i] == '{') mutableSetOf() else null)
                        if (scopes.size > 64) return false
                    }

                    '}', ']' -> {
                        if (scopes.isEmpty()) return false
                        scopes.removeAt(scopes.lastIndex)
                    }

                    '"' -> {
                        val start = i++
                        var escaped = false
                        while (i < line.length) {
                            val c = line[i++]
                            if (strictJson && c < ' ') return false
                            if (escaped) {
                                escaped = false
                            } else if (c == '\\') {
                                escaped = true
                            } else if (c == '"') {
                                break
                            }
                        }
                        if (i > line.length || line[i - 1] != '"') return false
                        var next = i
                        while (next < line.length && line[next].isWhitespace()) next++
                        if (next < line.length && line[next] == ':') {
                            val keys = scopes.lastOrNull() ?: return false
                            val key = (Json.parseToJsonElement(line.substring(start, i)) as JsonPrimitive).content
                            if (!keys.add(key)) return false
                        }
                        continue
                    }
                }
                i++
            }
            return scopes.isEmpty()
        }
    }

    private fun withRoot(
        root: Path,
        action: (SecureDirectoryStream<Path>) -> Unit,
    ) {
        fun descend(
            dir: SecureDirectoryStream<Path>,
            index: Int,
        ) {
            if (index == root.nameCount) {
                action(dir)
            } else {
                dir.newDirectoryStream(root.getName(index), LinkOption.NOFOLLOW_LINKS).use { descend(it, index + 1) }
            }
        }
        Files.newDirectoryStream(base.path).use { dir ->
            check(dir is SecureDirectoryStream<Path>) { "secure directory streams unavailable" }
            descend(dir, 0)
        }
    }
}
