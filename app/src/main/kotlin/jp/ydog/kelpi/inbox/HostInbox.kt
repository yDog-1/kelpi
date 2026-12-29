package jp.ydog.kelpi.inbox

import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.ChatViewState
import jp.ydog.kelpi.chat.SpaceScope
import jp.ydog.kelpi.hoststorage.SavedHostOwner.ProfileSummary
import jp.ydog.kelpi.session.ForegroundConnection
import java.util.UUID

internal data class InboxHost(
    val profile: ProfileSummary,
    val access: ForegroundConnection.Access,
) {
    val name: String get() = "${profile.username}@${profile.host}:${profile.port}"

    val readyChat: ChatController?
        get() = access.live?.takeIf { it.terminal != null }?.chat

    fun entries(
        view: ChatViewState,
        rows: List<InboxRow>,
    ): List<InboxEntry<InboxAgentKey>> {
        val spaces =
            view.groups
                .filter { it.scope is SpaceScope.Space }
                .flatMap { group -> group.sessions.mapNotNull { it.chat?.key?.let { key -> key to group.name } } }
                .groupBy({ it.first }, { it.second })
        return rows.map { row ->
            InboxEntry(
                InboxAgentKey(profile.id, row.agent),
                row,
                row.agent.terminal.id.value,
                name,
                spaces[row.agent].orEmpty().distinct(),
            )
        }
    }
}

internal data class InboxEntry<K>(
    val key: K,
    val row: InboxRow,
    val agentName: String,
    val hostName: String? = null,
    val spaces: List<String> = emptyList(),
)

internal fun <K> searchInbox(
    entries: List<InboxEntry<K>>,
    query: String,
): List<InboxEntry<K>> {
    val term = query.trim()
    if (term.isEmpty()) return entries
    return entries.filter {
        it.agentName.contains(term, ignoreCase = true) || it.hostName?.contains(term, ignoreCase = true) == true ||
            it.spaces.any { space -> space.contains(term, ignoreCase = true) }
    }
}

internal fun openInboxAgent(
    hosts: Map<UUID, InboxHost>,
    key: InboxAgentKey,
): ChatController? = hosts[key.host]?.readyChat?.takeIf { it.selectAgent(key.agent) }
