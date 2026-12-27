package jp.ydog.kelpi.inbox

import jp.ydog.kelpi.chat.Phase
import jp.ydog.kelpi.session.ChatUnavailableReason
import jp.ydog.kelpi.session.InventoryFreshness
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveInboxTest {
    private val terminal = TerminalTarget(TerminalId("terminal-1"))
    private val agent = LiveSession(terminal, PiProcess(42, "123"), PiSessionId("session-1"), null)
    private val working = SessionOption(terminal, agent, coreWorking = true)

    @Test
    fun terminalWorkingMarkerDoesNotEstablishAgentStatus() {
        assertEquals(InboxStatus.Unknown, liveInboxRows(listOf(working), InventoryFreshness.CURRENT, emptyMap()).single().status)
        assertEquals(
            InboxStatus.Unknown,
            liveInboxRows(listOf(working.copy(coreWorking = false)), InventoryFreshness.CURRENT, emptyMap()).single().status,
        )
        for (freshness in listOf(InventoryFreshness.STALE, InventoryFreshness.UNKNOWN)) {
            val row = liveInboxRows(listOf(working), freshness, emptyMap()).single()
            assertEquals(InboxStatus.Unknown, row.status)
            assertEquals(true, row.stale)
        }
    }

    @Test
    fun receivingIsWorkingOnlyForTheExactCurrentAgent() {
        val other = agent.copy(terminal = TerminalTarget(TerminalId("terminal-2")))
        val replacement = agent.copy(process = PiProcess(43, "124"))
        val phases = mapOf(agent.key to Phase.Receiving("response"))
        val options = listOf(working, SessionOption(other.terminal, other))

        assertEquals(
            listOf(InboxStatus.Working, InboxStatus.Unknown),
            liveInboxRows(options, InventoryFreshness.CURRENT, phases).map { it.status },
        )
        val stale = liveInboxRows(options, InventoryFreshness.STALE, phases)
        assertEquals(listOf(InboxStatus.Unknown, InboxStatus.Unknown), stale.map { it.status })
        assertEquals(listOf(true, true), stale.map { it.stale })
        assertEquals(
            InboxStatus.Unknown,
            liveInboxRows(listOf(working.copy(chat = replacement)), InventoryFreshness.CURRENT, phases).single().status,
        )
        assertEquals(InboxStatus.Unknown, liveInboxRows(listOf(working), InventoryFreshness.CURRENT, emptyMap()).single().status)
        assertEquals(
            InboxStatus.Unknown,
            liveInboxRows(listOf(working), InventoryFreshness.CURRENT, mapOf(agent.key to Phase.Awaiting)).single().status,
        )
        assertEquals(
            InboxStatus.Unknown,
            liveInboxRows(
                listOf(working),
                InventoryFreshness.CURRENT,
                mapOf(agent.key to Phase.Interrupted("response")),
            ).single().status,
        )
    }

    @Test
    fun emptyInboxDistinguishesUnknownCheckingAndConfirmedInventory() {
        val checking = SessionOption(terminal, null, ChatUnavailableReason.CHECKING)
        val terminalOnly = SessionOption(terminal, null, ChatUnavailableReason.REMOTE_MACHINE)
        assertEquals(InboxEmptyState.Unavailable, inboxEmptyState(emptyList(), InventoryFreshness.UNKNOWN))
        assertEquals(InboxEmptyState.Unavailable, inboxEmptyState(listOf(checking), InventoryFreshness.STALE))
        assertEquals(InboxEmptyState.Checking, inboxEmptyState(listOf(checking), InventoryFreshness.CURRENT))
        assertEquals(InboxEmptyState.ConfirmedEmpty, inboxEmptyState(listOf(terminalOnly), InventoryFreshness.CURRENT))
        assertEquals(InboxEmptyState.ConfirmedEmpty, inboxEmptyState(emptyList(), InventoryFreshness.CURRENT))
    }

    @Test
    fun failedOrAmbiguousProbesDoNotConfirmAnEmptyInbox() {
        val checking = SessionOption(terminal, null, ChatUnavailableReason.CHECKING)
        val terminalOnly = SessionOption(terminal, null, ChatUnavailableReason.REMOTE_MACHINE)
        val unverifiedReasons =
            listOf(
                ChatUnavailableReason.INVALID_BINDING,
                ChatUnavailableReason.VERIFICATION_UNAVAILABLE,
                ChatUnavailableReason.EXTENSION_OR_FORWARDING,
                ChatUnavailableReason.AMBIGUOUS,
                null,
            )
        for (reason in unverifiedReasons) {
            val unverified = SessionOption(terminal, null, reason)
            assertEquals(InboxEmptyState.Unavailable, inboxEmptyState(listOf(unverified), InventoryFreshness.CURRENT))
            assertEquals(InboxEmptyState.Unavailable, inboxEmptyState(listOf(terminalOnly, unverified), InventoryFreshness.CURRENT))
            assertEquals(InboxEmptyState.Unavailable, inboxEmptyState(listOf(checking, unverified), InventoryFreshness.CURRENT))
        }
    }

    @Test
    fun omissionRemovesRowAndReplacementHasItsOwnIdentity() {
        assertEquals(emptyList<InboxRow>(), liveInboxRows(emptyList(), InventoryFreshness.CURRENT, emptyMap()))
        val replacement = agent.copy(process = PiProcess(43, "124"))
        val row = liveInboxRows(listOf(working.copy(chat = replacement)), InventoryFreshness.CURRENT, emptyMap()).single()
        assertEquals(replacement.key, row.agent)
        assertEquals(InboxStatus.Unknown, row.status)
        assertEquals(emptyList<InboxRow>(), liveInboxRows(listOf(working.copy(chat = null)), InventoryFreshness.CURRENT, emptyMap()))
    }
}
