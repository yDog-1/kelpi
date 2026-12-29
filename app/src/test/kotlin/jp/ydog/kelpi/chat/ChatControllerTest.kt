package jp.ydog.kelpi.chat

import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.DraftPersistence
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.BranchLeafId
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatSessionKey
import jp.ydog.kelpi.session.ChatText
import jp.ydog.kelpi.session.InventoryFreshness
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
import kotlinx.coroutines.CancellationException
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ChatControllerTest {
    @Test
    fun draftStatusAndRetryFollowPersistenceAndRejectStaleActions() =
        runBlocking {
            val scope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
            val store = ControlledStore()
            try {
                withTimeout(5_000) {
                    val first = LiveSession(TerminalTarget(TerminalId("one")), PiProcess(1, "1"), PiSessionId("one"), null)
                    val other = LiveSession(TerminalTarget(TerminalId("two")), PiProcess(2, "1"), PiSessionId("two"), null)
                    val client = Client(first, other)
                    val chat =
                        ChatController(
                            client,
                            DraftController(store, scope, Dispatchers.IO, persistent = true),
                            scope,
                            MutableStateFlow(HostTrustState.Snapshot()),
                        )
                    chat.select(first.terminal.id)
                    chat.state.first { it.option?.chat == first && it.draft?.status == DraftStatus.Saved }
                    assertTrue(chat.editDraft(first, "draft"))
                    store.started.await()
                    assertTrue(checkNotNull(chat.state.first { it.draft?.status == DraftStatus.Saving }.draft).editable)
                    store.release.countDown()
                    assertFalse(checkNotNull(chat.state.first { it.draft?.status == DraftStatus.Error }.draft).editable)
                    assertTrue("Keep an edit emitted before the error was rendered", chat.editDraft(first, "latest draft"))
                    chat.select(other.terminal.id)
                    chat.state.first { it.option?.chat == other && it.draft?.status == DraftStatus.Saved }
                    assertFalse(chat.editDraft(first, "stale"))
                    chat.retryDraft(first)
                    assertFalse(chat.editDraft(other, "x".repeat(65_537)))
                    assertTrue(chat.editDraft(other, "other draft"))
                    assertFalse(chat.editDraft(first, "stale again"))
                    chat.state.first { it.draft?.status == DraftStatus.Saved && it.draft.text == "other draft" }
                    val advanced = first.copy(leaf = BranchLeafId("settled"))
                    client.sessions.value = listOf(SessionOption(advanced.terminal, advanced), SessionOption(other.terminal, other))
                    chat.select(first.terminal.id)
                    chat.state.first { it.option?.chat == advanced && it.draft?.status == DraftStatus.Error }
                    chat.retryDraft(first)
                    chat.state.first { it.draft?.status == DraftStatus.Saved && it.draft.text == "latest draft" }
                    assertEquals("latest draft", store.read(first.session))
                    assertEquals("other draft", store.read(other.session))
                }
            } finally {
                store.release.countDown()
                scope.cancel()
            }
        }

    @Test
    fun inventoryFreshnessUpdatesWithoutChangingTheSelectedChatOrDraft() =
        scenario {
            assertEquals(InventoryFreshness.UNKNOWN, chat.state.value.inventoryFreshness)
            client.inventoryFreshness.value = InventoryFreshness.CURRENT
            chat.await { it.inventoryFreshness == InventoryFreshness.CURRENT }
            selectAndEdit(first, "draft")
            val selected = chat.await { it.draft?.text == "draft" }

            client.inventoryFreshness.value = InventoryFreshness.STALE
            val stale = chat.await { it.inventoryFreshness == InventoryFreshness.STALE }
            assertEquals(selected.sessions, stale.sessions)
            assertEquals(first, stale.option?.chat)
            assertEquals("draft", stale.draft?.text)

            client.inventoryFreshness.value = InventoryFreshness.CURRENT
            val refreshed = chat.await { it.inventoryFreshness == InventoryFreshness.CURRENT }
            assertEquals(first, refreshed.option?.chat)
            assertEquals("draft", refreshed.draft?.text)
        }

    @Test
    fun draftEditSurvivesBranchAdvanceButNotProcessReplacement() =
        scenario {
            selectAndEdit(first, "original")
            val advanced = first.copy(leaf = BranchLeafId("settled"))
            client.sessions.value = listOf(SessionOption(advanced.terminal, advanced))
            chat.await { it.option?.chat == advanced }
            assertTrue("Branch advance retains the same draft", chat.editDraft(first, "after settlement"))
            chat.await { it.draft?.text == "after settlement" }

            val replacement = advanced.copy(process = other.process)
            client.sessions.value = listOf(SessionOption(replacement.terminal, replacement))
            chat.await { it.option?.chat == replacement }
            assertFalse(chat.editDraft(advanced, "stale edit"))
            assertEquals(
                "after settlement",
                chat.state.value.draft
                    ?.text,
            )
        }

    @Test
    fun openingAnAgentKeepsItsDraftOnBranchAdvanceButRequiresReselectionAfterProcessReplacement() =
        scenario {
            client.inventoryFreshness.value = InventoryFreshness.CURRENT
            assertTrue(chat.selectAgent(first.key))
            chat.await { it.option?.chat == first && it.draft?.editable == true }
            assertTrue(chat.editDraft(first, "original draft"))

            val advanced = first.copy(leaf = BranchLeafId("advanced"))
            client.sessions.value = listOf(SessionOption(first.terminal, advanced))
            assertEquals("original draft", chat.await { it.option?.chat == advanced }.draft?.text)

            val replacement = advanced.copy(process = other.process)
            client.sessions.value = listOf(SessionOption(first.terminal, replacement))
            chat.await { it.option == null }
            assertFalse(chat.selectAgent(first.key))
            assertTrue(chat.selectAgent(replacement.key))
            val reopened = chat.await { it.option?.chat == replacement && it.draft?.editable == true }
            assertEquals("original draft", reopened.draft?.text)
        }

    @Test
    fun missingExactAgentDoesNotRetargetOrReopenWhenItReturns() =
        scenario {
            client.inventoryFreshness.value = InventoryFreshness.CURRENT
            assertTrue(chat.selectAgent(first.key))
            chat.await { it.option?.chat == first }
            client.sessions.value = listOf(SessionOption(other.terminal, other))
            chat.await { it.option == null }
            assertFalse(chat.selectAgent(first.key))
            assertEquals(null, chat.state.value.option)

            client.sessions.value = listOf(SessionOption(first.terminal, first), SessionOption(other.terminal, other))
            chat.await { it.sessions.any { option -> option.chat == first } }
            assertEquals(null, chat.state.value.option)
            assertTrue(chat.selectAgent(first.key))
            chat.await { it.option?.chat == first }
        }

    @Test
    fun openingAnInboxAgentRejectsUnverifiedInventoryEvenWhenItsKeyIsStillListed() =
        scenario {
            assertFalse(chat.selectAgent(first.key))
            client.inventoryFreshness.value = InventoryFreshness.CURRENT
            assertTrue(chat.selectAgent(first.key))
            client.inventoryFreshness.value = InventoryFreshness.STALE
            assertFalse(chat.selectAgent(first.key))
        }

    private class ControlledStore : DraftPersistence {
        private val delegate = InMemoryDraftPersistence()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        private var fail = true

        override fun read(session: PiSessionId): String? = delegate.read(session)

        override fun write(
            session: PiSessionId,
            text: String,
        ) {
            if (fail) {
                fail = false
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                throw IllegalStateException("storage unavailable")
            }
            delegate.write(session, text)
        }

        override fun clear(session: PiSessionId) = delegate.clear(session)

        override fun clearAll() = delegate.clearAll()
    }

    @Test
    fun settledResultsAndDraftsStayWithTheirLiveSessions() =
        scenario {
            client.onSend = { prompt ->
                client.publish(
                    ChatRun.Settled(prompt.session, prompt.request, ChatText("answer ${prompt.text}"), TextCompleteness.Complete),
                )
                SendOutcome.Accepted
            }
            selectAndEdit(first, "A")
            chat.send(first)
            chat.await { it.phase == Phase.Settled("answer A", TextCompleteness.Complete) }
            assertTrue(chat.editDraft(first, "draft A"))
            selectAndEdit(other, "B")
            chat.send(other)
            chat.await { it.phase == Phase.Settled("answer B", TextCompleteness.Complete) }
            chat.select(first.terminal.id)
            val restored = chat.await { it.option?.chat == first }
            assertEquals(Phase.Settled("answer A", TextCompleteness.Complete), restored.phase)
            assertEquals("draft A", restored.draft?.text)
            assertFalse(restored.canSend)
            assertEquals(listOf("A", "B"), client.prompts.map { it.text })
        }

    @Test
    fun concurrentRunsShowTheirOwnProgressAndResponsesAcrossSwitches() =
        scenario {
            selectAndEdit(first, "A")
            chat.send(first)
            chat.await { it.phase == Phase.Awaiting }
            val firstPrompt = client.prompts.single { it.session == first }
            client.publish(ChatRun.Receiving(first, firstPrompt.request, ChatText("working A")))
            chat.await { it.phase == Phase.Receiving("working A") }
            selectAndEdit(other, "B")
            chat.send(other)
            chat.await { it.phase == Phase.Awaiting && it.phases[first.key] == Phase.Receiving("working A") }
            val otherPrompt = client.prompts.single { it.session == other }
            client.publish(ChatRun.Receiving(other, otherPrompt.request, ChatText("working B")))
            chat.await { it.phases[first.key] == Phase.Receiving("working A") && it.phases[other.key] == Phase.Receiving("working B") }
            client.publish(ChatRun.Settled(other, otherPrompt.request, ChatText("answer B"), TextCompleteness.Complete))
            chat.await { it.phase == Phase.Settled("answer B", TextCompleteness.Complete) }
            assertTrue(chat.editDraft(other, "draft B"))
            chat.select(first.terminal.id)
            chat.await { it.option?.chat == first && it.phase == Phase.Receiving("working A") }
            client.publish(ChatRun.Settled(first, firstPrompt.request, ChatText("answer A"), TextCompleteness.Complete))
            val firstDone = chat.await { it.phase == Phase.Settled("answer A", TextCompleteness.Complete) }
            assertEquals(Phase.Settled("answer B", TextCompleteness.Complete), firstDone.phases[other.key])
            assertTrue(chat.editDraft(first, "draft A"))
            chat.select(other.terminal.id)
            val otherDone = chat.await { it.option?.chat == other && it.draft?.text == "draft B" }
            assertEquals(Phase.Settled("answer B", TextCompleteness.Complete), otherDone.phase)
            chat.select(first.terminal.id)
            assertEquals("draft A", chat.await { it.option?.chat == first && it.draft?.text == "draft A" }.draft?.text)
            assertEquals(listOf("A", "B"), client.prompts.map { it.text })
        }

    @Test
    fun replacementDoesNotInheritDisappearedSessionsResultAfterAnotherSessionSends() =
        scenario {
            client.onSend = { prompt ->
                client.publish(
                    ChatRun.Settled(prompt.session, prompt.request, ChatText("answer ${prompt.text}"), TextCompleteness.Complete),
                )
                SendOutcome.Accepted
            }
            selectAndEdit(first, "A")
            chat.send(first)
            chat.await { it.phase == Phase.Settled("answer A", TextCompleteness.Complete) }

            client.sessions.value = listOf(SessionOption(other.terminal, other))
            selectAndEdit(other, "B")
            chat.send(other)
            chat.await { it.phase == Phase.Settled("answer B", TextCompleteness.Complete) }

            val replacement = first.copy(process = PiProcess(3, "1"))
            client.sessions.value = listOf(SessionOption(replacement.terminal, replacement), SessionOption(other.terminal, other))
            chat.select(replacement.terminal.id)
            val selected = chat.await { it.option?.chat == replacement && it.draft != null }
            assertEquals(Phase.Idle, selected.phase)
            assertTrue(chat.editDraft(replacement, "replacement"))
            assertTrue(chat.await { it.draft?.text == "replacement" }.canSend)
            assertEquals(listOf("A", "B"), client.prompts.map { it.text })
        }

    @Test
    fun reconnectsStayWithTheirSessionsWhenSelectionChanges() =
        scenario {
            client.interruptSend()
            selectAndEdit(first, "A")
            chat.send(first)
            chat.await { it.phase == Phase.Unknown && it.canReconnect }
            selectAndEdit(other, "B")
            chat.send(other)
            chat.await { it.phase == Phase.Unknown && it.canReconnect }
            val firstReceipt = CompletableDeferred<Unit>()
            val otherReceipt = CompletableDeferred<Unit>()
            client.onReconnect = { session ->
                if (session == first) firstReceipt.await() else otherReceipt.await()
                val prompt = client.prompts.single { it.session == session }
                client.publish(ChatRun.Settled(session, prompt.request, ChatText("recovered ${prompt.text}"), TextCompleteness.Complete))
            }
            chat.select(first.terminal.id)
            chat.await { it.option?.chat == first && it.canReconnect }
            chat.reconnect(first)
            chat.reconnect(first)
            chat.await { it.reconnecting }
            chat.select(other.terminal.id)
            chat.await { it.option?.chat == other && it.canReconnect }
            chat.reconnect(other)
            chat.await { it.reconnecting }
            otherReceipt.complete(Unit)
            val recoveredOther = chat.await { it.phase == Phase.Settled("recovered B", TextCompleteness.Complete) && !it.reconnecting }
            assertEquals("", recoveredOther.draft?.text)
            chat.select(first.terminal.id)
            chat.await { it.option?.chat == first && it.reconnecting }
            firstReceipt.complete(Unit)
            val recoveredFirst = chat.await { it.phase == Phase.Settled("recovered A", TextCompleteness.Complete) && !it.reconnecting }
            assertEquals("", recoveredFirst.draft?.text)
            assertEquals(client.prompts.map { it.request }.toSet(), client.statusChecks.toSet())
            assertEquals(2, client.statusChecks.size)
        }

    @Test
    fun acknowledgementClearsOnlyTheSentRevisionWithoutAView() =
        scenario {
            val answer = CompletableDeferred<SendOutcome>()
            client.onSend = { answer.await() }
            selectAndEdit(first, "prompt")
            chat.send(first)
            chat.send(first)
            client.started.await()
            chat.editDraft(first, "newer")
            chat.editDraft(first, "prompt")
            chat.select(other.terminal.id)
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
            chat.await { it.draft?.text == "different prompt" }
            chat.select(first.terminal.id)
            val receipt = CompletableDeferred<Unit>()
            client.onReconnect = {
                receipt.await()
                val prompt = client.prompts.single()
                client.publish(ChatRun.Settled(prompt.session, prompt.request, ChatText("response"), TextCompleteness.Complete))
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
    fun staleFollowUpRetiresThePreviousReply() = assertRejectedFollowUpRetiresReply(SendOutcome.Stale, null)

    @Test
    fun rejectedFollowUpRetiresThePreviousReply() = assertRejectedFollowUpRetiresReply(SendOutcome.Rejected("not admitted"), "not admitted")

    private fun assertRejectedFollowUpRetiresReply(
        outcome: SendOutcome,
        reason: String?,
    ) = scenario {
        val next = settleBeforeDraftHandling()
        val restored = reconnectChat(next)
        assertEquals(Phase.Settled("response", TextCompleteness.Complete), restored.state.value.phase)
        assertTrue(restored.editDraft(next, "follow up"))
        client.onSend = { outcome }
        restored.send(next)
        assertEquals("follow up", restored.await { it.phase == Phase.Rejected(reason) }.draft?.text)
        assertNull("Superseded reply must not occupy a recovery slot", recovery.turns[next.key])
        val reconnected = reconnectChat(next).state.value
        assertEquals(Phase.Idle, reconnected.phase)
        assertEquals("follow up", reconnected.draft?.text)
        assertEquals(listOf("prompt", "follow up"), client.prompts.map { it.text })
    }

    @Test
    fun reconnectRetiresThePreviousReplyWhenTheFollowUpWasCancelledBeforeAdmission() =
        scenario {
            val next = settleBeforeDraftHandling()
            selectAndEdit(next, "follow up")
            val cancelled = CompletableDeferred<Unit>()
            client.onSend = {
                cancelled.complete(Unit)
                throw CancellationException()
            }
            chat.send(next)
            cancelled.await()
            val reconnected = reconnectChat(next).state.value
            assertEquals(Phase.Idle, reconnected.phase)
            assertEquals("follow up", reconnected.draft?.text)
            assertNull("Superseded reply must not occupy a recovery slot", recovery.turns[next.key])
            assertEquals(listOf("prompt"), client.prompts.map { it.text })
        }

    @Test
    fun trustFailureOnTheNextSendDoesNotPutASettledAttemptBackInFlight() =
        scenario {
            val next = settleBeforeDraftHandling()
            val previous = chat.state.value.phase
            selectAndEdit(next, "follow up")
            client.onSend = {
                client.removeRun(first)
                rejectTrust(HostTrustFailure.Reason.CHANGED)
            }
            chat.send(next)
            val blocked = chat.await { it.trustFailure != null }
            assertEquals(previous, blocked.phase)
            assertEquals("follow up", blocked.draft?.text)
            trust.value = HostTrustState.Snapshot()
            chat.await { it.canSend }
            assertEquals(previous, reconnectChat(next).state.value.phase)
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
            chat.editDraft(first, "new edit")
            chat.editDraft(first, "prompt")
            client.onReconnect = {
                client.publish(ChatRun.Settled(original.session, original.request, ChatText("recovered"), TextCompleteness.Complete))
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
                client.publish(ChatRun.Settled(first, RequestId("wrong"), ChatText("other response"), TextCompleteness.Complete))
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
        private val scope: CoroutineScope,
    ) {
        val first = session("one", 1)
        val other = session("two", 2)
        val client = Client(first, other)
        val store = InMemoryDraftPersistence()
        val trust = MutableStateFlow(HostTrustState.Snapshot())
        val recovery = ChatRecovery()
        private val drafts = DraftController(store, scope, Dispatchers.Unconfined)
        val chat = ChatController(client, drafts, scope, trust, recovery)

        suspend fun settleBeforeDraftHandling(): LiveSession {
            selectAndEdit(first, "prompt")
            val next = first.copy(leaf = BranchLeafId("next"))
            client.onSend = { prompt ->
                val run = ChatRun.Settled(first, prompt.request, ChatText("response"), TextCompleteness.Complete)
                recovery.turns.start(first, prompt.request, "token")
                recovery.turns.settle(run)
                client.publish(run)
                client.sessions.value = listOf(SessionOption(first.terminal, next))
                assertEquals("prompt", drafts.drafts.value[first.session]?.text)
                SendOutcome.Accepted
            }
            chat.send(first)
            chat.await { it.phase is Phase.Settled && it.draft?.text == "" }
            return next
        }

        suspend fun reconnectChat(session: LiveSession): ChatController {
            client.removeRun(session)
            return ChatController(client, drafts, scope, trust, recovery).also { fresh ->
                fresh.await { it.option?.chat == session && it.draft?.editable == true }
            }
        }

        fun rejectTrust(reason: HostTrustFailure.Reason): Nothing {
            trust.value = HostTrustState.Snapshot(reason)
            throw HostTrustFailure(reason)
        }

        suspend fun ChatController.await(predicate: (ChatViewState) -> Boolean): ChatViewState = state.first(predicate)

        suspend fun selectAndEdit(
            session: LiveSession,
            text: String,
        ) {
            chat.select(session.terminal.id)
            chat.await { it.option?.chat == session && it.draft?.status == DraftStatus.Ready }
            assertTrue(chat.editDraft(session, text))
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
        override val inventoryFreshness = MutableStateFlow(InventoryFreshness.UNKNOWN)
        override val runs = MutableStateFlow<Map<ChatSessionKey, ChatRun>>(emptyMap())
        val prompts = mutableListOf<Prompt>()
        val statusChecks = mutableListOf<RequestId>()
        val started = CompletableDeferred<Unit>()
        var sendCalls = 0
        var onSend: suspend (Prompt) -> SendOutcome = { SendOutcome.Accepted }
        var onReconnect: suspend (LiveSession) -> Unit = {}

        fun publish(run: ChatRun) {
            runs.value = runs.value + (run.session.key to run)
        }

        fun removeRun(session: LiveSession) {
            runs.value = runs.value - session.key
        }

        fun interruptSend() {
            onSend = { prompt ->
                publish(ChatRun.Interrupted(prompt.session, prompt.request, ChatText("")))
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

        override suspend fun reconnect(session: LiveSession) {
            statusChecks.add(checkNotNull(runs.value[session.key]).request)
            onReconnect(session)
        }
    }
}
