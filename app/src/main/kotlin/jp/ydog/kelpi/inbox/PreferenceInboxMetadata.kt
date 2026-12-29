package jp.ydog.kelpi.inbox

import android.content.Context
import java.util.UUID

internal class PreferenceInboxMetadata(
    private val context: Context,
) : InboxMetadata {
    override fun read(key: InboxAgentKey): InboxFlags {
        val bits = preferences(key.host).getInt(key.preferenceKey(), 0)
        return InboxFlags(pinned = bits and PINNED != 0, unread = bits and UNREAD != 0)
    }

    override fun write(
        key: InboxAgentKey,
        flags: InboxFlags,
    ) {
        val bits = (if (flags.pinned) PINNED else 0) or (if (flags.unread) UNREAD else 0)
        val editor = preferences(key.host).edit()
        if (bits == 0) editor.remove(key.preferenceKey()) else editor.putInt(key.preferenceKey(), bits)
        editor.apply()
    }

    override fun removeHost(host: UUID) {
        // Flush any queued apply() before deleting the file for a retired saved host.
        check(preferences(host).edit().clear().commit()) { "Could not clear Inbox metadata" }
        context.deleteSharedPreferences(fileName(host))
    }

    private fun preferences(host: UUID) = context.getSharedPreferences(fileName(host), Context.MODE_PRIVATE)

    private fun fileName(host: UUID) = "inbox-v1-$host"

    private fun InboxAgentKey.preferenceKey(): String =
        listOf(agent.terminal.id.value, agent.process.pid.toString(), agent.process.startTicks, agent.session.value)
            .joinToString(separator = "") { "${it.length}:$it" }

    private companion object {
        const val PINNED = 1
        const val UNREAD = 2
    }
}
