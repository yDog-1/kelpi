package jp.ydog.kelpi.chat

import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatText
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPhaseTest {
    private val session = LiveSession(TerminalTarget(TerminalId("one")), PiProcess(1, "1"), PiSessionId("one"), null)
    private val other = LiveSession(TerminalTarget(TerminalId("two")), PiProcess(2, "2"), PiSessionId("two"), null)
    private val request = RequestId("request")
    private val attempt = Attempt(session, request, Phase.Awaiting, DraftSnapshot("draft", 1))

    @Test
    fun waitsForResponseTextAfterPromptIsAccepted() {
        val acknowledged = ChatRun.Receiving(session, request, ChatText(""))
        assertEquals(Phase.Awaiting, phaseFor(session, attempt, acknowledged))
        val firstResponse = acknowledged.copy(text = ChatText("hello"))
        assertEquals(Phase.Receiving("hello"), phaseFor(session, attempt, firstResponse))
    }

    @Test
    fun responseBelongsOnlyToItsSessionAndRequest() {
        val run = ChatRun.Receiving(session, request, ChatText("hello"))
        assertEquals(Phase.Receiving("hello"), phaseFor(session, attempt, run))
        assertEquals(Phase.Idle, phaseFor(other, attempt, run))
        assertEquals(Phase.Awaiting, phaseFor(session, attempt, run.copy(request = RequestId("old"))))
        assertEquals(Phase.Receiving("hello"), phaseFor(session, attempt, run))
    }

    @Test
    fun outcomeRemainsUnknownUntilMatchingEvidenceArrives() {
        val unknown = attempt.copy(phase = Phase.Unknown)
        assertEquals(Phase.Unknown, phaseFor(session, unknown, null))
        val unconfirmed = ChatRun.Interrupted(session, request, ChatText(""))
        assertEquals(Phase.Unknown, phaseFor(session, unknown, unconfirmed))
        val interrupted = unconfirmed.copy(text = ChatText("partial"))
        assertEquals(Phase.Interrupted("partial"), phaseFor(session, unknown, interrupted))
        assertEquals(
            Phase.Settled("done", TextCompleteness.Unknown),
            phaseFor(session, unknown, ChatRun.Settled(session, request, ChatText("done"), TextCompleteness.Unknown)),
        )
    }

    @Test
    fun reconnectRequiresAnInterruptedAttemptInTheSelectedStructuredSession() {
        val run = ChatRun.Interrupted(session, request, ChatText(""))
        assertFalse(canReconnect(session, attempt.copy(phase = Phase.Sending), run))
        assertFalse(canReconnect(null, attempt, run))
        assertFalse(canReconnect(other, attempt, run))
        assertFalse(canReconnect(session, attempt, run.copy(request = RequestId("old"))))
        assertFalse(canReconnect(session, attempt, ChatRun.Receiving(session, request, ChatText("part"))))
        assertTrue(canReconnect(session, attempt, run))
        assertTrue(canReconnect(session, attempt.copy(phase = Phase.Unknown), run))
    }

    @Test
    fun sendingAndRejectionDoNotShowOldResponse() {
        val run = ChatRun.Receiving(session, request, ChatText("old"))
        assertEquals(Phase.Sending, phaseFor(session, attempt.copy(phase = Phase.Sending), run))
        val rejected = Phase.Rejected("denied")
        assertEquals(rejected, phaseFor(session, attempt.copy(phase = rejected), run))
    }
}
