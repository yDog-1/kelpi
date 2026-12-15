package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.protocol.JsonLineCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionClientTest {
    private val terminal = TerminalTarget(TerminalId("host:terminal"))
    private val live = LiveSession(terminal, PiProcess(42, "123"), PiSessionId("session"), BranchLeafId("leaf"))

    @Test
    fun `fake offers chat and terminal-only sessions and streams a response`() =
        runBlocking {
            val other = TerminalTarget(TerminalId("host:other"))
            val fake = FakeSessionClient(listOf(SessionOption(terminal, live), SessionOption(other, null)))
            assertEquals(listOf(terminal, other), fake.sessions.value.map { it.terminal })
            val request = RequestId("one")
            assertEquals(SendOutcome.Accepted, fake.send(live, request, "hello"))
            fake.updateRun(ChatRun.Receiving(live, request, ChatText("h")))
            fake.updateRun(ChatRun.Receiving(live, request, ChatText("hi")))
            assertEquals(ChatRun.Receiving(live, request, ChatText("hi")), fake.currentRun.value)
            fake.updateRun(ChatRun.Interrupted(live, request, ChatText("hi")))
            assertEquals(ChatRun.Interrupted(live, request, ChatText("hi")), fake.currentRun.value)
            fake.updateRun(ChatRun.Settled(live, request, ChatText("hi there"), TextCompleteness.Unknown))
            assertEquals(ChatRun.Settled(live, request, ChatText("hi there"), TextCompleteness.Unknown), fake.currentRun.value)
        }

    @Test
    fun `unknown send is not replayed on reconnect and stale branch is rejected`() =
        runBlocking {
            val fake = FakeSessionClient(listOf(SessionOption(terminal, live)))
            val request = RequestId("one")
            fake.nextOutcome = SendOutcome.Unknown
            assertEquals(SendOutcome.Unknown, fake.send(live, request, "hello"))
            fake.reconnect()
            assertEquals(listOf(request to "hello"), fake.submitted)
            assertEquals(SendOutcome.Rejected("duplicate request"), fake.send(live, request, "hello"))
            fake.updateSessions(listOf(SessionOption(terminal, live.copy(leaf = BranchLeafId("new")))))
            assertEquals(SendOutcome.Stale, fake.send(live, RequestId("two"), "old branch"))
            assertEquals(listOf(request to "hello"), fake.submitted)
        }

    @Test(expected = IllegalArgumentException::class)
    fun `response snapshot cannot exceed the proven limit`() {
        ChatText("x".repeat(65_537))
    }

    @Test
    fun `android sdk codec is available to the app`() {
        val codec = JsonLineCodec()
        val message = "{\"jsonrpc\":\"2.0\"}"
        assertEquals(message, codec.feed(codec.encode(message)).message)
    }
}
