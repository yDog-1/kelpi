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
            assertEquals(ChatRun.Receiving(live, request, ChatText("hi")), fake.runs.value[live.key])
            fake.updateRun(ChatRun.Interrupted(live, request, ChatText("hi")))
            assertEquals(ChatRun.Interrupted(live, request, ChatText("hi")), fake.runs.value[live.key])
            fake.updateRun(ChatRun.Settled(live, request, ChatText("hi there"), TextCompleteness.Unknown))
            assertEquals(ChatRun.Settled(live, request, ChatText("hi there"), TextCompleteness.Unknown), fake.runs.value[live.key])
        }

    @Test
    fun `settlement keeps the original run and only the newly offered leaf accepts another prompt`() =
        runBlocking {
            val other = TerminalTarget(TerminalId("host:other"))
            val fake = FakeSessionClient(listOf(SessionOption(terminal, live), SessionOption(other, null)))
            var cursor = live
            for (number in 1..2) {
                val request = RequestId("turn-$number")
                assertEquals(SendOutcome.Accepted, fake.send(cursor, request, "prompt $number"))
                val settled = ChatRun.Settled(cursor, request, ChatText("response $number"), TextCompleteness.Complete)
                fake.updateRun(settled)
                assertEquals(settled, fake.runs.value[live.key])
                assertEquals(SendOutcome.Stale, fake.send(cursor, RequestId("old-$number"), "old leaf"))
                val (chatOption, otherOption) = fake.sessions.value
                assertEquals(SessionOption(other, null), otherOption)
                val next = checkNotNull(chatOption.chat)
                assertEquals(cursor, next.copy(leaf = cursor.leaf))
                cursor = next
            }
            assertEquals(SendOutcome.Accepted, fake.send(cursor, RequestId("turn-3"), "prompt 3"))
            assertEquals((1..3).map { RequestId("turn-$it") to "prompt $it" }, fake.submitted)
        }

    @Test
    fun `unknown send is not replayed on reconnect and stale branch is rejected`() =
        runBlocking {
            val fake = FakeSessionClient(listOf(SessionOption(terminal, live)))
            val request = RequestId("one")
            fake.nextOutcome = SendOutcome.Unknown
            assertEquals(SendOutcome.Unknown, fake.send(live, request, "hello"))
            fake.reconnect(live)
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
