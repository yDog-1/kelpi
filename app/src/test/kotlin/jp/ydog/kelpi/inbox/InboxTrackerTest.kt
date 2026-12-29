package jp.ydog.kelpi.inbox

import jp.ydog.kelpi.session.InventoryFreshness
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiActivity
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class InboxTrackerTest {
    private val host = UUID(0, 1)
    private val store = MemoryInboxMetadata()
    private val inbox = InboxTracker(host, store)
    private val first = agent("terminal-1", 41)
    private val second = agent("terminal-2", 42)

    @Test
    fun pinAndReadActionsAffectOnlyTheTappedRowEvenWithTheSameName() {
        establishUnread()
        val names = mapOf(first.key to "Agent", second.key to "Agent")
        assertEquals(listOf("Agent", "Agent"), inbox.rows.value.map { names.getValue(it.agent) })

        inbox.togglePin(second.key)
        inbox.markRead(second.key)
        observe(PiActivity.Done, PiActivity.NeedsInput) // Repeated samples do not undo Mark read.
        assertFlags(inbox, first, pinned = false, unread = true)
        assertFlags(inbox, second, pinned = true, unread = false)

        inbox.togglePin(second.key)
        assertFlags(inbox, second, pinned = false, unread = false)
        observe(PiActivity.Done, PiActivity.Working)
        observe(PiActivity.Done, PiActivity.Done)
        assertFlags(inbox, second, pinned = false, unread = true)
    }

    @Test
    fun renameKeepsFlagsButRemovalAndReplacementNeverShowTheOldPinOrUnread() {
        establishUnread()
        inbox.togglePin(first.key)
        val renamed = mapOf(first.key to "Renamed", second.key to "Agent")
        val pinned = inbox.rows.value.single { it.pinned }
        assertEquals("Renamed", renamed.getValue(pinned.agent))

        inbox.update(listOf(option(second, PiActivity.NeedsInput)), InventoryFreshness.CURRENT, emptyMap())
        inbox.markRead(first.key) // A tap from a row that disappeared is ignored.
        assertEquals(listOf(second.key), inbox.rows.value.map { it.agent })
        assertTrue(store.read(InboxAgentKey(host, first.key)).unread)

        val replacements =
            listOf(
                first.copy(process = first.process.copy(startTicks = "999")),
                first.copy(session = PiSessionId("new-session")),
            )
        for (replacement in replacements) {
            inbox.update(listOf(option(replacement, PiActivity.Done)), InventoryFreshness.CURRENT, emptyMap())
            assertEquals(first.terminal, replacement.terminal)
            assertFlags(inbox, replacement, pinned = false, unread = false)
        }
    }

    @Test
    fun reconnectPreservesFlagsAndBaselinesFirstKnownSampleWithoutInventingUnread() {
        establishUnread()
        inbox.togglePin(first.key)
        inbox.togglePin(second.key)
        inbox.markRead(second.key)

        inbox.update(listOf(option(second, PiActivity.Working)), InventoryFreshness.STALE, emptyMap())
        inbox.togglePin(second.key) // Stale rows cannot be edited.
        assertFlags(inbox, second, pinned = true, unread = false)
        val reconnected = InboxTracker(host, store)
        observe(PiActivity.Unknown, null, reconnected)
        assertFlags(reconnected, first, pinned = true, unread = true)
        assertFlags(reconnected, second, pinned = true, unread = false)
        observe(PiActivity.Idle, PiActivity.Done, reconnected)
        assertFlags(reconnected, second, pinned = true, unread = false)
        observe(PiActivity.Idle, PiActivity.Unknown, reconnected)
        observe(PiActivity.Idle, PiActivity.NeedsInput, reconnected)
        assertFlags(reconnected, second, pinned = true, unread = false)
    }

    @Test
    fun identicalPiKeysOnDifferentSavedHostsDoNotShareFlags() {
        establishUnread()
        inbox.togglePin(first.key)
        val otherHost = InboxTracker(UUID(0, 2), store)
        observe(PiActivity.Done, PiActivity.NeedsInput, otherHost)
        assertFlags(otherHost, first, pinned = false, unread = false)
        otherHost.togglePin(second.key)
        store.removeHost(host)
        assertEquals(InboxFlags(), store.read(InboxAgentKey(host, first.key)))
        assertFlags(otherHost, second, pinned = true, unread = false)
    }

    private fun establishUnread() {
        observe(PiActivity.Working, PiActivity.Idle)
        observe(PiActivity.Done, PiActivity.NeedsInput)
    }

    private fun observe(
        a: PiActivity?,
        b: PiActivity?,
        tracker: InboxTracker = inbox,
    ) {
        tracker.update(listOf(option(first, a), option(second, b)), InventoryFreshness.CURRENT, emptyMap())
    }

    private fun assertFlags(
        tracker: InboxTracker,
        agent: LiveSession,
        pinned: Boolean,
        unread: Boolean,
    ) {
        val row = tracker.rows.value.single { it.agent == agent.key }
        assertEquals(InboxFlags(pinned, unread), InboxFlags(row.pinned, row.unread))
    }

    private fun agent(
        address: String,
        pid: Int,
    ) = LiveSession(TerminalTarget(TerminalId(address)), PiProcess(pid, "123"), PiSessionId("session-$pid"), null)

    private fun option(
        session: LiveSession,
        activity: PiActivity?,
    ) = SessionOption(session.terminal, session, piActivity = activity)
}
