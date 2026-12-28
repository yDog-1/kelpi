package jp.ydog.kelpi.history

import jp.ydog.kelpi.session.BranchLeafId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val HISTORY_PAGE_SIZE = 16

internal data class HistoryCursor(
    val epoch: String,
    val anchor: String?,
    val tail: String?,
)

internal enum class HistoryDirection { Older, Newer }

internal sealed interface LiveHistoryResult {
    data object Unsupported : LiveHistoryResult

    data object Changed : LiveHistoryResult

    data object Unavailable : LiveHistoryResult

    data class Page(
        val epoch: String,
        val leaf: BranchLeafId?,
        val entries: List<HistoryEntry>,
        val older: Boolean,
        val newer: Boolean,
    ) : LiveHistoryResult
}

internal data class HistoryEntry(
    val id: String,
    val parts: List<HistoryPart>,
    val omitted: Boolean,
)

internal enum class HistoryRole { User, Assistant, ToolCall, ToolResult }

internal data class HistoryPart(
    val role: HistoryRole,
    val text: String,
    val tool: String? = null,
)

internal fun JsonObject.historyString(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun historyEntry(record: JsonObject): HistoryEntry {
    val id = requireNotNull(record.historyString("id")).also { require(it.length in 1..1024) }
    val parts = mutableListOf<HistoryPart>()
    var omitted = false

    fun content(
        message: JsonObject,
        role: HistoryRole,
    ) {
        val tool = if (role == HistoryRole.ToolResult) message.historyString("toolName") else null

        fun text(value: String) {
            if (value.length > 65_536) omitted = true
            if (value.isNotEmpty()) parts += HistoryPart(role, value.take(65_536), tool)
        }
        when (val body = message["content"]) {
            is JsonPrimitive -> {
                if (body.isString) text(body.content) else omitted = true
            }

            is JsonArray -> {
                body.forEach { block ->
                    val obj = block as? JsonObject
                    when (obj?.historyString("type")) {
                        "text" -> {
                            obj.historyString("text")?.let(::text) ?: run { omitted = true }
                        }

                        "toolCall" -> {
                            if (role == HistoryRole.Assistant) {
                                val args = obj["arguments"]?.toString().orEmpty()
                                if (args.length > 65_536) omitted = true
                                parts += HistoryPart(HistoryRole.ToolCall, args.take(65_536), obj.historyString("name"))
                            } else {
                                omitted = true
                            }
                        }

                        else -> {
                            omitted = true
                        }
                    }
                }
            }

            else -> {
                omitted = true
            }
        }
    }

    when (record.historyString("type")) {
        "message" -> {
            val message = record["message"] as? JsonObject
            when (message?.historyString("role")) {
                "user" -> content(message, HistoryRole.User)
                "assistant" -> content(message, HistoryRole.Assistant)
                "toolResult" -> content(message, HistoryRole.ToolResult)
                else -> omitted = true
            }
        }

        "custom_message" -> {
            if (record.historyString("customType") == "kelpi-s02-prompt") {
                content(record, HistoryRole.User)
            } else {
                omitted = true
            }
        }

        "model_change", "thinking_level_change", "session_info", "label" -> {
            Unit
        }

        else -> {
            omitted = true
        }
    }
    return HistoryEntry(id, parts, omitted)
}

/** Keep a contiguous range of the current branch, including non-renderable entries for cursors. */
internal data class LiveHistoryWindow(
    val epoch: String,
    val leaf: BranchLeafId?,
    val entries: List<HistoryEntry>,
    val older: Boolean,
) {
    fun cursor(direction: HistoryDirection): HistoryCursor =
        HistoryCursor(
            epoch,
            if (direction == HistoryDirection.Older) entries.firstOrNull()?.id else entries.lastOrNull()?.id,
            entries.lastOrNull()?.id,
        )

    fun merge(
        page: LiveHistoryResult.Page,
        direction: HistoryDirection,
    ): LiveHistoryWindow {
        val pageIds = page.entries.mapTo(HashSet()) { it.id }
        check(epoch == page.epoch && entries.none { it.id in pageIds })
        return when (direction) {
            HistoryDirection.Older -> copy(entries = page.entries + entries, older = page.older)
            HistoryDirection.Newer -> copy(entries = entries + page.entries, leaf = if (page.newer) leaf else page.leaf)
        }
    }
}
