package jp.ydog.kelpi.inbox

import jp.ydog.kelpi.chat.Phase
import jp.ydog.kelpi.session.ChatSessionKey
import jp.ydog.kelpi.session.InventoryFreshness
import jp.ydog.kelpi.session.PiActivity
import jp.ydog.kelpi.session.SessionOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

internal data class InboxAgentKey(
    val host: UUID,
    val agent: ChatSessionKey,
)

internal data class InboxFlags(
    val pinned: Boolean = false,
    val unread: Boolean = false,
)

internal interface InboxMetadata {
    fun read(key: InboxAgentKey): InboxFlags

    fun write(
        key: InboxAgentKey,
        flags: InboxFlags,
    )

    fun removeHost(host: UUID)
}

internal class MemoryInboxMetadata : InboxMetadata {
    private val entries = mutableMapOf<InboxAgentKey, InboxFlags>()

    override fun read(key: InboxAgentKey): InboxFlags = entries[key] ?: InboxFlags()

    override fun write(
        key: InboxAgentKey,
        flags: InboxFlags,
    ) {
        if (flags == InboxFlags()) entries.remove(key) else entries[key] = flags
    }

    override fun removeHost(host: UUID) {
        entries.keys.removeAll { it.host == host }
    }
}

/** One observer per live connection. Only the user-facing flags survive a gap in observation. */
internal class InboxTracker(
    private val host: UUID,
    private val metadata: InboxMetadata,
) {
    private var previous = emptyMap<ChatSessionKey, PiActivity>()
    private val mutableRows = MutableStateFlow(emptyList<InboxRow>())
    val rows = mutableRows.asStateFlow()

    fun update(
        sessions: List<SessionOption>,
        freshness: InventoryFreshness,
        phases: Map<ChatSessionKey, Phase>,
    ) {
        val current =
            if (freshness == InventoryFreshness.CURRENT) {
                sessions
                    .mapNotNull { option ->
                        val key = option.chat?.key ?: return@mapNotNull null
                        val activity = option.piActivity?.takeUnless { it == PiActivity.Unknown } ?: return@mapNotNull null
                        key to activity
                    }.toMap()
            } else {
                emptyMap()
            }
        for ((agent, activity) in current) {
            val before = previous[agent] ?: continue
            if (before != activity && (activity == PiActivity.Done || activity == PiActivity.NeedsInput)) {
                val key = InboxAgentKey(host, agent)
                val flags = metadata.read(key)
                if (!flags.unread) metadata.write(key, flags.copy(unread = true))
            }
        }
        previous = current
        mutableRows.value =
            liveInboxRows(sessions, freshness, phases).map { row ->
                val flags = metadata.read(InboxAgentKey(host, row.agent))
                row.copy(pinned = flags.pinned, unread = flags.unread)
            }
    }

    fun togglePin(agent: ChatSessionKey) = edit(agent) { it.copy(pinned = !it.pinned) }

    fun markRead(agent: ChatSessionKey) = edit(agent) { it.copy(unread = false) }

    private fun edit(
        agent: ChatSessionKey,
        change: (InboxFlags) -> InboxFlags,
    ) {
        val visible = mutableRows.value
        val row = visible.singleOrNull { it.agent == agent && !it.stale } ?: return
        val key = InboxAgentKey(host, agent)
        val before = metadata.read(key)
        val after = change(before)
        if (after == before) return
        metadata.write(key, after)
        mutableRows.value = visible.map { if (it == row) it.copy(pinned = after.pinned, unread = after.unread) else it }
    }
}
