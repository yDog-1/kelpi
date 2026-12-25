package jp.ydog.kelpi.inbox

import jp.ydog.kelpi.session.ChatSessionKey
import jp.ydog.kelpi.session.SessionOption

internal enum class InboxStatus { NeedsYou, Done, Working, Idle, Unknown }

internal data class InboxObservation(
    val status: InboxStatus,
    val stale: Boolean = false,
)

internal data class InboxRow(
    val agent: ChatSessionKey,
    val status: InboxStatus,
    val stale: Boolean,
)

internal fun inboxRows(
    sessions: List<SessionOption>,
    observations: Map<ChatSessionKey, InboxObservation>,
): List<InboxRow> =
    sessions.mapNotNull { option ->
        val agent = option.chat?.key ?: return@mapNotNull null
        val observation = observations[agent]
        val stale = observation?.stale == true
        val status = if (stale) InboxStatus.Unknown else observation?.status ?: InboxStatus.Unknown
        InboxRow(agent, status, stale)
    }
