package jp.ydog.kelpi.inbox

import jp.ydog.kelpi.chat.Phase
import jp.ydog.kelpi.session.ChatSessionKey
import jp.ydog.kelpi.session.ChatUnavailableReason
import jp.ydog.kelpi.session.InventoryFreshness
import jp.ydog.kelpi.session.PiActivity
import jp.ydog.kelpi.session.SessionOption

internal enum class InboxStatus { NeedsYou, Done, Working, Idle, Unknown }

internal enum class InboxEmptyState { ConfirmedEmpty, Checking, Unavailable }

internal fun inboxEmptyState(
    sessions: List<SessionOption>,
    freshness: InventoryFreshness,
): InboxEmptyState =
    when {
        freshness != InventoryFreshness.CURRENT -> InboxEmptyState.Unavailable

        sessions.any {
            it.chat == null &&
                when (it.chatUnavailableReason) {
                    ChatUnavailableReason.INVALID_BINDING,
                    ChatUnavailableReason.VERIFICATION_UNAVAILABLE,
                    ChatUnavailableReason.EXTENSION_OR_FORWARDING,
                    ChatUnavailableReason.AMBIGUOUS,
                    null,
                    -> true

                    ChatUnavailableReason.CHECKING, ChatUnavailableReason.REMOTE_MACHINE -> false
                }
        } -> InboxEmptyState.Unavailable

        sessions.any { it.chatUnavailableReason == ChatUnavailableReason.CHECKING } -> InboxEmptyState.Checking

        else -> InboxEmptyState.ConfirmedEmpty
    }

internal data class InboxObservation(
    val status: InboxStatus,
    val stale: Boolean = false,
)

internal data class InboxRow(
    val agent: ChatSessionKey,
    val status: InboxStatus,
    val stale: Boolean,
    val pinned: Boolean = false,
    val unread: Boolean = false,
)

internal fun liveInboxRows(
    sessions: List<SessionOption>,
    freshness: InventoryFreshness,
    phases: Map<ChatSessionKey, Phase>,
): List<InboxRow> =
    inboxRows(
        sessions,
        sessions
            .mapNotNull { option ->
                option.chat?.key?.let { key ->
                    key to
                        InboxObservation(
                            status = option.inboxStatus(phases[key]),
                            stale = freshness != InventoryFreshness.CURRENT,
                        )
                }
            }.toMap(),
    )

private fun SessionOption.inboxStatus(phase: Phase?): InboxStatus =
    when {
        piActivity == PiActivity.NeedsInput -> InboxStatus.NeedsYou

        // An exact reply stream can start after the last idle sample (and works with older bridges).
        phase is Phase.Receiving -> InboxStatus.Working

        piActivity == PiActivity.Done -> InboxStatus.Done

        piActivity == PiActivity.Working -> InboxStatus.Working

        piActivity == PiActivity.Idle -> InboxStatus.Idle

        else -> InboxStatus.Unknown
    }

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
