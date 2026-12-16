package jp.ydog.kelpi.chat

import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.BranchLeafId
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatText
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.SessionClient
import jp.ydog.kelpi.session.SessionOption
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import jp.ydog.kelpi.transport.HostTrustFailure
import jp.ydog.kelpi.transport.HostTrustState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatControllerTest {
    @Test
    fun acknowledgementClearsOnlyTheSentRevisionWithoutAView() =
        scenario {
            val answer = CompletableDeferred<SendOutcome>()
            client.onSend = { answer.await() }
            selectAndEdit(first, "prompt")
            chat.send(first)
            chat.send(first)
            client.started.await()
            chat.select(other.terminal.id)
            chat.drafts.edit(first.session, "newer")
            chat.drafts.edit(first.session, "prompt")
            answer.complete(SendOutcome.Accepted)
            chat.await { it.option?.chat == other }
            chat.select(first.terminal.id)
            val resumed = chat.await { it.phase == Phase.Awaiting }
            assertEquals("prompt", resumed.draft?.text)
            assertEquals(listOf("prompt"), client.prompts.map { it.text })
        }

    @Test
    fun unknownSendUsesExplicitStatusAndClearsTheOriginalDraftWithoutAView() =
        scenario {
            client.interruptSend()
            selectAndEdit(first, "prompt")
            chat.send(first)
            val interrupted = chat.await { it.phase == Phase.Unknown && it.canReconnect }
            assertEquals("prompt", interrupted.draft?.text)
            assertTrue(client.statusChecks.isEmpty())
            selectAndEdit(other, "different prompt")
            assertFalse(chat.await { it.draft?.text == "different prompt" }.canSend)
            chat.send(other)
            chat.select(first.terminal.id)
            val receipt = CompletableDeferred<Unit>()
            client.onReconnect = {
                receipt.await()
                val prompt = client.prompts.single()
                client.currentRun.value = ChatRun.Settled(prompt.session, prompt.request, ChatText("response"), TextCompleteness.Complete)
            }
            chat.reconnect(first)
            chat.reconnect(first)
            chat.await { it.reconnecting }
            chat.select(other.terminal.id)
            chat.await { it.option?.chat == other }
            receipt.complete(Unit)
            chat.await { !it.reconnecting }
            chat.select(first.terminal.id)
            val recovered = chat.await { it.phase is Phase.Settled }
            val original = client.prompts.single()
            assertEquals(listOf(original.request), client.statusChecks)
            assertEquals(Phase.Settled("response", TextCompleteness.Complete), recovered.phase)
            assertEquals("", recovered.draft?.text)
            assertNull(store.read(first.session))
            assertEquals("different prompt", store.read(other.session))
        }

    @Test
    fun acknowledgementClearsUnchangedDraftWhenAnotherSessionIsSelected() =
        scenario {
            val answer = CompletableDeferred<SendOutcome>()
            client.onSend = { answer.await() }
            selectAndEdit(first, "prompt")
            chat.send(first)
            client.started.await()
            selectAndEdit(other, "my other draft")
            answer.complete(SendOutcome.Accepted)
            while (store.read(first.session) != null) yield()
            assertEquals("my other draft", store.read(other.session))
            chat.select(first.terminal.id)
            assertEquals("", chat.await { it.phase == Phase.Awaiting }.draft?.text)
        }

    @Test
    fun staleAndRejectedSendsKeepDraft() =
        scenario {
            selectAndEdit(first, "prompt")
            client.onSend = { SendOutcome.Stale }
            chat.send(first)
            assertEquals("prompt", chat.await { it.phase == Phase.Rejected(null) }.draft?.text)
            client.onSend = { SendOutcome.Rejected("denied") }
            chat.send(first)
            assertEquals("prompt", chat.await { it.phase == Phase.Rejected("denied") }.draft?.text)
            assertEquals("prompt", store.read(first.session))
        }

    @Test
    fun sendReadsTrustBeforeTheRenderedStateCatchesUp() =
        scenario {
            selectAndEdit(first, "prompt")
            chat.await { it.canSend }
            trust.value = HostTrustState.Snapshot(HostTrustFailure.Reason.UNKNOWN)
            assertTrue(chat.state.value.canSend)
            chat.send(first)
            val blocked = chat.await { !it.canSend }
            assertEquals(HostTrustFailure.Reason.UNKNOWN, blocked.trustFailure)
            assertEquals(Phase.Idle, blocked.phase)
            assertEquals(0, client.sendCalls)
        }

    @Test
    fun trustFailureBeforeWriteKeepsDraftAndIsNotUnknown() =
        scenario {
            selectAndEdit(first, "prompt")
            client.onSend = { rejectTrust(HostTrustFailure.Reason.CHANGED) }
            chat.send(first)
            val blocked = chat.await { it.trustFailure != null }
            assertEquals(HostTrustFailure.Reason.CHANGED, blocked.trustFailure)
            assertEquals(Phase.Idle, blocked.phase)
            assertEquals("prompt", blocked.draft?.text)
            assertFalse(blocked.canSend)
            assertFalse(blocked.canReconnect)
            chat.send(first)
            trust.value = HostTrustState.Snapshot()
            chat.await { it.canSend }
            assertTrue(client.prompts.isEmpty())
            assertEquals(1, client.sendCalls)
        }

    @Test
    fun trustFailureOnTheNextSendDoesNotPutASettledAttemptBackInFlight() =
        scenario {
            selectAndEdit(first, "prompt")
            val next = first.copy(leaf = BranchLeafId("next"))
            client.onSend = { prompt ->
                client.currentRun.value = ChatRun.Settled(first, prompt.request, ChatText("response"), TextCompleteness.Complete)
                client.sessions.value = listOf(SessionOption(first.terminal, next))
                SendOutcome.Accepted
            }
            chat.send(first)
            val previous = chat.await { it.phase is Phase.Settled }
            selectAndEdit(next, "follow up")
            client.onSend = {
                client.currentRun.value = null
                rejectTrust(HostTrustFailure.Reason.CHANGED)
            }
            chat.send(next)
            val blocked = chat.await { it.trustFailure != null }
            assertEquals(previous.phase, blocked.phase)
            assertEquals("follow up", blocked.draft?.text)
            trust.value = HostTrustState.Snapshot()
            chat.await { it.canSend }
            assertEquals(listOf("prompt"), client.prompts.map { it.text })
        }

    @Test
    fun trustFailureCheckingStatusKeepsAttemptUntilExplicitRetry() =
        scenario {
            client.interruptSend()
            selectAndEdit(first, "prompt")
            chat.send(first)
            chat.await { it.canReconnect }
            client.onReconnect = { rejectTrust(HostTrustFailure.Reason.UNKNOWN) }
            chat.reconnect(first)
            val blocked = chat.await { it.trustFailure != null }
            assertEquals(HostTrustFailure.Reason.UNKNOWN, blocked.trustFailure)
            assertEquals(Phase.Unknown, blocked.phase)
            assertEquals("prompt", blocked.draft?.text)
            assertFalse(blocked.canReconnect)
            assertFalse(blocked.canSend)
            chat.reconnect(first)
            chat.send(first)
            trust.value = HostTrustState.Snapshot()
            chat.await { it.canReconnect }
            val original = client.prompts.single()
            assertEquals(listOf(original.request), client.statusChecks)
            chat.drafts.edit(first.session, "new edit")
            chat.drafts.edit(first.session, "prompt")
            client.onReconnect = {
                client.currentRun.value =
                    ChatRun.Settled(original.session, original.request, ChatText("recovered"), TextCompleteness.Complete)
                client.sessions.value = listOf(SessionOption(first.terminal, first.copy(leaf = BranchLeafId("next"))))
            }
            chat.reconnect(first)
            assertEquals("prompt", chat.await { it.phase is Phase.Settled && !it.reconnecting }.draft?.text)
            assertEquals(listOf(original.request, original.request), client.statusChecks)
            assertEquals(1, client.sendCalls)
        }

    @Test
    fun statusForADifferentRequestDoesNotClearDraft() =
        scenario {
            client.interruptSend()
            selectAndEdit(first, "prompt")
            chat.send(first)
            chat.await { it.canReconnect }
            client.onReconnect = {
                client.currentRun.value = ChatRun.Settled(first, RequestId("wrong"), ChatText("other response"), TextCompleteness.Complete)
            }
            chat.reconnect(first)
            chat.await { !it.reconnecting && !it.canReconnect }
            assertEquals("prompt", store.read(first.session))
            assertEquals(Phase.Unknown, chat.state.value.phase)
        }

    private fun scenario(test: suspend Fixture.() -> Unit) =
        runBlocking {
            val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
            try {
                withTimeout(5_000) { Fixture(scope).test() }
            } finally {
                scope.cancel()
            }
        }

    private class Fixture(
        scope: CoroutineScope,
    ) {
        val first = session("one", 1)
        val other = session("two", 2)
        val client = Client(first, other)
        val store = InMemoryDraftPersistence()
        val trust = MutableStateFlow(HostTrustState.Snapshot())
        val chat = ChatController(client, DraftController(store, scope, Dispatchers.Unconfined), scope, trust)

        fun rejectTrust(reason: HostTrustFailure.Reason): Nothing {
            trust.value = HostTrustState.Snapshot(reason)
            throw HostTrustFailure(reason)
        }

        suspend fun ChatController.await(predicate: (ChatController.State) -> Boolean): ChatController.State = state.first(predicate)

        suspend fun selectAndEdit(
            session: LiveSession,
            text: String,
        ) {
            chat.select(session.terminal.id)
            chat.await { it.option?.chat == session && it.draft?.loading == false }
            assertTrue(chat.drafts.edit(session.session, text))
        }

        private fun session(
            name: String,
            pid: Int,
        ) = LiveSession(TerminalTarget(TerminalId(name)), PiProcess(pid, "1"), PiSessionId(name), null)
    }

    private class Client(
        vararg sessions: LiveSession,
    ) : SessionClient {
        data class Prompt(
            val session: LiveSession,
            val request: RequestId,
            val text: String,
        )

        override val sessions = MutableStateFlow(sessions.map { SessionOption(it.terminal, it) })
        override val currentRun = MutableStateFlow<ChatRun?>(null)
        val prompts = mutableListOf<Prompt>()
        val statusChecks = mutableListOf<RequestId>()
        val started = CompletableDeferred<Unit>()
        var sendCalls = 0
        var onSend: suspend (Prompt) -> SendOutcome = { SendOutcome.Accepted }
        var onReconnect: suspend () -> Unit = {}

        fun interruptSend() {
            onSend = { prompt ->
                currentRun.value = ChatRun.Interrupted(prompt.session, prompt.request, ChatText(""))
                SendOutcome.Unknown
            }
        }

        override suspend fun send(
            session: LiveSession,
            request: RequestId,
            text: String,
        ): SendOutcome {
            sendCalls++
            val prompt = Prompt(session, request, text)
            started.complete(Unit)
            return onSend(prompt).also { prompts.add(prompt) }
        }

        override suspend fun reconnect() {
            statusChecks.add(checkNotNull(currentRun.value).request)
            onReconnect()
        }
    }
}
