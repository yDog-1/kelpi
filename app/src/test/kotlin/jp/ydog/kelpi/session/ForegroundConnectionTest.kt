package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.chat.DraftStatus
import jp.ydog.kelpi.hoststorage.SavedHostOpenException
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.ForegroundConnection.Phase
import jp.ydog.kelpi.transport.HostTrustFailure
import jp.ydog.kelpi.transport.HostTrustFailure.Reason.CHANGED
import jp.ydog.kelpi.transport.HostTrustFailure.Reason.UNKNOWN
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import jp.ydog.kelpi.chat.Phase as ChatPhase

class ForegroundConnectionTest {
    private enum class Command { CORE, BRIDGE }

    private val profileId = UUID.randomUUID()
    private val target = TerminalTarget(TerminalId("term"))
    private val identity = """{"pid":42,"startTicks":"100","sessionId":"pi","leafId":"leaf"}"""
    private val request = RequestId("original")

    @Test
    fun onlyExplicitConnectOpensAndAnInjectedOwnerRetainsItsReadyClient() =
        foregroundTest {
            val opened = mutableListOf<Command>()
            val core = CoreReplies()
            val owner =
                owner(structuredTarget = null) { command ->
                    opened += command
                    core
                }
            assertEquals(profileId, owner.profileId)
            assertEquals(Phase.Disconnected, owner.state.value.phase)
            assertTrue(opened.isEmpty())

            owner.connect()
            owner.connect()
            val ready = owner.ready()
            assertEquals(listOf(Command.CORE), opened)
            assertEquals(listOf(SessionOption(target, null)), ready.client.sessions.value)
            assertSame(ready.client, owner.ready().client)

            owner.disconnect()
            assertTrue(core.closed)
            assertEquals(Phase.Disconnected, owner.state.value.phase)
        }

    @Test
    fun configuredTerminalWithoutMatchingLivePidDoesNotOfferChat() =
        foregroundTest {
            val owner =
                owner { command ->
                    when (command) {
                        Command.CORE -> CoreReplies(pid = 43)
                        Command.BRIDGE -> identityReply()
                    }
                }
            owner.connect()
            assertEquals(
                listOf(SessionOption(target, null)),
                owner
                    .ready()
                    .client.sessions.value,
            )
            owner.disconnect()
        }

    @Test
    fun discoveryTrustFailureSurvivesDisconnectWithoutFallingBack() =
        foregroundTest {
            val opened = mutableListOf<Command>()
            var bridgeTrusted = false
            val owner =
                owner { command ->
                    opened += command
                    when (command) {
                        Command.CORE -> CoreReplies()
                        Command.BRIDGE -> if (bridgeTrusted) identityReply() else throw HostTrustFailure(UNKNOWN)
                    }
                }
            owner.connect()
            owner.state.first { it.phase == Phase.Disconnected && it.trustFailure == UNKNOWN }
            owner.disconnect()
            assertEquals(UNKNOWN, owner.state.value.trustFailure)
            assertEquals(listOf(Command.CORE, Command.BRIDGE), opened)

            bridgeTrusted = true
            owner.connect()
            val ready = owner.ready()
            assertEquals(
                PiProcess(42, "100"),
                ready.client.sessions.value
                    .single()
                    .chat
                    ?.process,
            )
            assertNull(owner.state.value.trustFailure)
            assertEquals(listOf(Command.CORE, Command.BRIDGE, Command.CORE, Command.BRIDGE), opened)
            owner.disconnect()
        }

    @Test
    fun trustFailureOnPromptOpenBlocksBothOperationsWithoutMakingAnUnknownRun() =
        foregroundTest {
            var bridgeOpens = 0
            val owner =
                owner { command ->
                    when (command) {
                        Command.CORE -> CoreReplies()
                        Command.BRIDGE -> if (++bridgeOpens == 1) identityReply() else throw HostTrustFailure(CHANGED)
                    }
                }
            owner.connect()
            val client = owner.ready().client
            val session =
                checkNotNull(
                    client.sessions.value
                        .single()
                        .chat,
                )
            assertEquals(CHANGED, trustFailure { client.send(session, request, "prompt") })
            assertEquals(CHANGED, owner.state.value.trustFailure)
            assertNull(client.runs.value[session.key])
            assertEquals(CHANGED, trustFailure { client.send(session, request, "prompt") })
            assertEquals(CHANGED, trustFailure { client.reconnect(session) })
            assertEquals(2, bridgeOpens)
            owner.disconnect()
            assertEquals(CHANGED, owner.state.value.trustFailure)
        }

    @Test
    fun recheckingTrustDoesNotReplayPromptOrReplaceUnconfirmedRun() =
        foregroundTest {
            val messages = mutableListOf<JsonObject>()
            val probe = CoreReplies()
            var bridgeTrusted = true
            var coreTrusted = true
            var coreOpens = 0
            val owner =
                owner { command ->
                    when (command) {
                        Command.CORE -> {
                            if (!coreTrusted) throw HostTrustFailure(CHANGED)
                            if (++coreOpens == 1) CoreReplies() else probe
                        }

                        Command.BRIDGE -> {
                            if (!bridgeTrusted) throw HostTrustFailure(CHANGED)
                            BridgeReply { message ->
                                messages += message
                                when (message.field("op")) {
                                    "identity" -> identityResponse()
                                    "prompt-v4" -> null
                                    "status" -> settledResponse(message)
                                    else -> error("unexpected Pi request: $message")
                                }
                            }
                        }
                    }
                }
            owner.connect()
            val client = owner.ready().client
            val live = checkNotNull(owner.access.first().live)
            val terminal = checkNotNull(live.terminal)
            val session =
                checkNotNull(
                    client.sessions.value
                        .single()
                        .chat,
                )
            val text = " original prompt\n "
            assertEquals(SendOutcome.Unknown, client.send(session, request, text))
            val original = ChatRun.Interrupted(session, request, ChatText(""))
            assertEquals(original, client.runs.value[session.key])
            assertEquals(text, messages.last().field("text"))

            bridgeTrusted = false
            assertEquals(CHANGED, trustFailure { client.reconnect(session) })
            val blocked = owner.access.first()
            assertEquals(CHANGED, blocked.summary.trustFailure)
            assertNull(blocked.live)
            assertNull(live.terminal)
            assertFalse(terminal.ownerScope.isActive)
            assertTrue(runCatching { terminal.attach.open(session.terminal, 80u, 24u) }.exceptionOrNull() is CancellationException)
            assertEquals(original, client.runs.value[session.key])
            assertEquals(CHANGED, trustFailure { client.send(session, RequestId("different"), "new prompt") })
            coreTrusted = false
            assertFalse(owner.retryTrust())
            assertEquals(CHANGED, owner.state.value.trustFailure)

            coreTrusted = true
            bridgeTrusted = true
            assertTrue(owner.retryTrust())
            assertTrue(probe.closed)
            assertSame(client, owner.ready().client)
            val restored = checkNotNull(owner.access.first().live)
            assertSame(live.chat, restored.chat)
            val restoredTerminal = checkNotNull(restored.terminal)
            assertTrue(restoredTerminal.ownerScope.isActive)
            assertNull(live.terminal)
            assertNull(owner.state.value.trustFailure)
            assertEquals(original, client.runs.value[session.key])
            assertEquals(listOf("identity", "prompt-v4"), messages.map { it.field("op") })

            client.reconnect(session)
            assertEquals(ChatRun.Settled(session, request, ChatText("done"), TextCompleteness.Unknown), client.runs.value[session.key])
            assertEquals(listOf("identity", "prompt-v4", "status"), messages.map { it.field("op") })
            assertEquals(messages[1]["token"], messages[2]["token"])
            owner.disconnect()
        }

    @Test
    fun retryTrustKeepsChatUsableAfterTheOldSendReceivesItsRejection() =
        foregroundTest {
            val dispatcher = HoldDispatches(coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
            val opened = mutableListOf<Command>()
            val operations = mutableListOf<String>()
            val core = CoreReplies()
            val probe = CoreReplies()
            var rejection = CHANGED
            val owner =
                owner(chatDispatcher = dispatcher) { command ->
                    opened += command
                    when (command) {
                        Command.CORE -> {
                            if (opened.size == 1) core else probe
                        }

                        Command.BRIDGE -> {
                            if (opened.size == 2) {
                                BridgeReply { message ->
                                    operations += message.field("op")
                                    identityResponse()
                                }
                            } else {
                                if (opened.size == 3) dispatcher.hold = true
                                throw HostTrustFailure(rejection)
                            }
                        }
                    }
                }
            owner.connect()
            val ready = owner.ready()
            val live = ready.live
            val terminal = checkNotNull(live.terminal)
            val chat = live.chat
            val options = ready.client.sessions.value
            val session = checkNotNull(options.single().chat)
            chat.select(target.id)
            chat.state.first { it.draft?.status == DraftStatus.Ready }
            assertTrue(chat.editDraft(session, "keep this draft"))
            chat.state.first { it.canSend }

            val retryOpens = listOf(Command.CORE, Command.BRIDGE, Command.BRIDGE, Command.CORE)
            try {
                chat.send(session)
                chat.state.first { it.phase == ChatPhase.Sending }
                owner.state.first { it.trustFailure == CHANGED }
                assertNull(live.terminal)
                assertFalse(terminal.ownerScope.isActive)

                // The bridge worker and this test share a dispatcher. Finish its current turn,
                // but leave the chat's queued rejection undelivered while the pin is rechecked.
                yield()
                dispatcher.hold = false
                assertTrue(owner.retryTrust())
                val restored = owner.ready().live
                assertSame(chat, restored.chat)
                assertTrue(checkNotNull(restored.terminal).ownerScope.isActive)
                assertTrue(probe.closed)
                assertEquals(retryOpens, opened)
                assertEquals(listOf("identity"), operations)
                assertEquals(ChatPhase.Sending, chat.state.value.phase)

                dispatcher.release()
                val recovered = chat.state.first { it.phase == ChatPhase.Idle }
                assertNull(owner.state.value.trustFailure)
                assertNull("old rejection must not re-block chat", recovered.trustFailure)
                assertTrue(recovered.canSend)
                assertEquals("keep this draft", recovered.draft?.text)
                assertTrue(owner.retryTrust())
                assertEquals(retryOpens, opened)
                assertEquals(listOf("identity"), operations)

                rejection = UNKNOWN
                chat.send(session)
                val blocked = chat.state.first { it.trustFailure == UNKNOWN && it.phase == ChatPhase.Idle }
                assertEquals(UNKNOWN, owner.state.value.trustFailure)
                assertFalse(blocked.canSend)
                assertFalse(blocked.canReconnect)
                assertNull(restored.terminal)
                chat.send(session)
                yield()
                assertEquals(retryOpens + Command.BRIDGE, opened)
                assertEquals(listOf("identity"), operations)
            } finally {
                dispatcher.release()
                owner.close()
            }
            assertTrue(core.closed)
        }

    @Test
    fun disconnectJoinsCancelledOpenAndClosesItsLateTransportWithoutPublishingReady() =
        foregroundTest {
            val entered = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val late = CoreReplies()
            val owner =
                owner { command ->
                    assertEquals(Command.CORE, command)
                    entered.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (_: CancellationException) {
                        cancelled.complete(Unit)
                        withContext(NonCancellable) { release.await() }
                        late
                    }
                }
            owner.connect()
            entered.await()
            val disconnect = async(start = CoroutineStart.UNDISPATCHED) { owner.disconnect() }
            try {
                cancelled.await()
                assertEquals(Phase.Disconnecting, owner.state.value.phase)
                assertFalse(disconnect.isCompleted)
                owner.connect()
            } finally {
                release.complete(Unit)
            }
            disconnect.await()
            assertTrue(late.closed)
            assertEquals(Phase.Disconnected, owner.state.value.phase)
        }

    @Test
    fun disconnectJoinsPromptCleanupWithoutAbortingPiAndCloseRevokesTheOwner() =
        foregroundTest {
            val messages = mutableListOf<String>()
            val sent = CompletableDeferred<Unit>()
            val cleaning = CompletableDeferred<Unit>()
            val releaseCleanup = CompletableDeferred<Unit>()
            val cores = mutableListOf<CoreReplies>()
            val owner =
                owner { command ->
                    when (command) {
                        Command.CORE -> {
                            CoreReplies().also(cores::add)
                        }

                        Command.BRIDGE -> {
                            BridgeReply { message ->
                                val op = message.field("op")
                                messages += op
                                if (op == "identity") {
                                    identityResponse()
                                } else {
                                    sent.complete(Unit)
                                    try {
                                        awaitCancellation()
                                    } finally {
                                        withContext(NonCancellable) {
                                            cleaning.complete(Unit)
                                            releaseCleanup.await()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            owner.connect()
            val client = owner.ready().client
            val session =
                checkNotNull(
                    client.sessions.value
                        .single()
                        .chat,
                )
            val result = async { client.send(session, request, "sent once") }
            sent.await()
            val disconnect = async { owner.disconnect() }
            try {
                cleaning.await()
                assertFalse(disconnect.isCompleted)
                assertFalse(cores.single().closed)
            } finally {
                releaseCleanup.complete(Unit)
            }
            disconnect.await()
            assertTrue(cores.single().closed)
            assertEquals(SendOutcome.Unknown, result.await())
            assertEquals(ChatRun.Interrupted(session, request, ChatText("")), client.runs.value[session.key])

            owner.connect()
            owner.ready()
            owner.close()
            owner.connect()
            assertEquals(Phase.Closed, owner.state.value.phase)
            assertTrue(cores.all(CoreReplies::closed))
            assertEquals(listOf("identity", "prompt-v4", "identity"), messages)
        }

    @Test
    fun coreEofInterruptsTheOldClientAndReconnectsWithoutReplay() =
        foregroundTest {
            val messages = mutableListOf<String>()
            val sent = CompletableDeferred<Unit>()
            val cleaning = CompletableDeferred<Unit>()
            val releaseCleanup = CompletableDeferred<Unit>()
            val cores = mutableListOf<CoreReplies>()
            val owner =
                owner { command ->
                    when (command) {
                        Command.CORE -> {
                            CoreReplies().also(cores::add)
                        }

                        Command.BRIDGE -> {
                            BridgeReply { message ->
                                val op = message.field("op")
                                messages += op
                                if (op == "identity") {
                                    identityResponse()
                                } else {
                                    assertEquals("prompt-v4", op)
                                    sent.complete(Unit)
                                    try {
                                        awaitCancellation()
                                    } finally {
                                        withContext(NonCancellable) {
                                            cleaning.complete(Unit)
                                            releaseCleanup.await()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

            owner.connect()
            val ready = owner.ready()
            val terminal = checkNotNull(ready.live.terminal)
            val client = ready.client
            val session =
                checkNotNull(
                    client.sessions.value
                        .single()
                        .chat,
                )
            val result = async { client.send(session, request, "sent once") }
            sent.await()

            val first = cores.single()
            try {
                first.endInput()
                first.transportClosed.await()
                assertNull(ready.live.terminal)
                val phase = withTimeoutOrNull(3_000) { owner.state.first { it.phase != ready }.phase }
                assertEquals("phase after Core closed", Phase.Reconnecting, phase ?: owner.state.value.phase)
                assertFalse(terminal.ownerScope.isActive)
                cleaning.await()
                owner.connect()
                assertEquals(1, cores.size)
            } finally {
                releaseCleanup.complete(Unit)
            }

            assertEquals(SendOutcome.Unknown, result.await())
            assertEquals(ChatRun.Interrupted(session, request, ChatText("")), client.runs.value[session.key])
            assertEquals(1, cores.size)
            assertEquals(listOf("identity", "prompt-v4"), messages)

            val fresh = owner.ready()
            assertEquals(2, cores.size)
            assertTrue(checkNotNull(fresh.live.terminal).ownerScope.isActive)
            assertEquals(
                session.key,
                fresh.client.sessions.value
                    .single()
                    .chat
                    ?.key,
            )
            assertNull(fresh.live.chat.state.value.option)
            assertNull(fresh.client.runs.value[session.key])
            assertEquals(listOf("identity", "prompt-v4", "identity"), messages)
            owner.close()
        }

    @Test
    fun silentCoreWaitsForProbeDeadlineThenReconnects() =
        foregroundTest {
            val first = CoreReplies()
            val probes = mutableListOf<String>()
            val silent =
                object : ByteStreamTransport by first {
                    override suspend fun write(
                        source: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        if (source[offset] != '{'.code.toByte()) {
                            val frame = BinaryFrameCodec().feed(source, offset, length).single()
                            val method = Json.parseToJsonElement(frame.payload.decodeToString()).jsonObject.field("method")
                            if (method == "server.status") {
                                probes += method
                                return length
                            }
                        }
                        return first.write(source, offset, length)
                    }
                }
            var opens = 0
            val owner =
                owner(structuredTarget = null, liveness = CoreLiveness(10, 100)) {
                    if (++opens == 1) silent else CoreReplies()
                }

            owner.connect()
            owner.ready()
            owner.state.first { it.phase == Phase.Reconnecting }
            assertEquals(listOf("server.status", "server.status"), probes)
            owner.ready()
            assertEquals(2, opens)
            assertTrue(first.closed)
            owner.close()
        }

    @Test
    fun replacementPiIsNotSelectedAndCannotReceiveTheOldSessionSend() =
        foregroundTest {
            val first = CoreReplies()
            var opens = 0
            val operations = mutableListOf<String>()
            val owner =
                owner { command ->
                    when (command) {
                        Command.CORE -> {
                            if (++opens == 1) first else CoreReplies()
                        }

                        Command.BRIDGE -> {
                            BridgeReply { message ->
                                operations += message.field("op")
                                if (opens == 1) identityResponse() else identityResponse().replace("100", "101")
                            }
                        }
                    }
                }

            owner.connect()
            val oldSession =
                checkNotNull(
                    owner
                        .ready()
                        .client.sessions.value
                        .single()
                        .chat,
                )
            first.endInput()
            owner.state.first { it.phase == Phase.Reconnecting }
            val fresh = owner.ready()
            val replacement =
                checkNotNull(
                    fresh.client.sessions.value
                        .single()
                        .chat,
                )
            assertFalse(oldSession.key == replacement.key)
            assertNull(fresh.live.chat.state.value.option)
            assertEquals(SendOutcome.Stale, fresh.client.send(oldSession, request, "not for replacement"))
            assertEquals(listOf("identity", "identity"), operations)
            owner.close()
        }

    @Test
    fun firstOpenFailureRequiresExplicitConnect() =
        foregroundTest {
            var opens = 0
            val owner =
                owner(structuredTarget = null) {
                    opens++
                    throw SavedHostOpenException(SavedHostOpenException.Reason.CONNECTION_FAILED)
                }

            owner.connect()
            owner.state.first { it.phase == Phase.Failed }
            assertEquals(1, opens)
            owner.close()
        }

    @Test
    fun retriesTransientOpenButStopsOnAuthenticationFailure() =
        foregroundTest {
            val core = CoreReplies()
            var opens = 0
            val owner =
                owner(structuredTarget = null) {
                    when (++opens) {
                        1 -> core
                        2 -> throw SavedHostOpenException(SavedHostOpenException.Reason.OPEN_TIMEOUT)
                        3 -> throw SavedHostOpenException(SavedHostOpenException.Reason.AUTHENTICATION_FAILED)
                        else -> error("unexpected retry")
                    }
                }

            owner.connect()
            owner.ready()
            core.endInput()
            owner.state.first { it.phase == Phase.Reconnecting }
            owner.state.first { it.phase == Phase.Failed }
            assertEquals(3, opens)
            owner.close()
        }

    @Test
    fun disconnectWhileReconnectingPreventsFreshOpenUntilExplicitConnect() =
        foregroundTest {
            val first = CoreReplies()
            val freshOpen = CompletableDeferred<Unit>()
            val owner =
                owner(structuredTarget = null) {
                    if (!first.closed) {
                        first
                    } else {
                        freshOpen.complete(Unit)
                        CoreReplies()
                    }
                }

            owner.connect()
            owner.ready()
            first.endInput()
            owner.state.first { it.phase == Phase.Reconnecting }
            owner.disconnect()
            assertEquals(Phase.Disconnected, owner.state.value.phase)
            assertNull(withTimeoutOrNull(750) { freshOpen.await() })

            owner.connect()
            owner.ready()
            assertTrue(freshOpen.isCompleted)
            owner.close()
        }

    @Test
    fun reconnectHostKeyRejectionRemainsBlocked() =
        foregroundTest {
            val core = CoreReplies()
            var opens = 0
            val owner =
                owner(structuredTarget = null) {
                    if (++opens == 1) core else throw HostTrustFailure(CHANGED)
                }

            owner.connect()
            owner.ready()
            core.endInput()
            val blocked = owner.state.first { it.phase == Phase.Disconnected && it.trustFailure == CHANGED }
            assertEquals(CHANGED, blocked.trustFailure)
            assertEquals(2, opens)
            owner.close()
        }

    @Test
    fun closeDuringCoreLossCleanupPreventsAnExplicitConnect() =
        foregroundTest {
            val cores = mutableListOf<CoreReplies>()
            val owner = owner(structuredTarget = null) { CoreReplies().also(cores::add) }
            val cleaning = CompletableDeferred<Unit>()
            val releaseCleanup = CompletableDeferred<Unit>()

            owner.connect()
            owner.ready().scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        cleaning.complete(Unit)
                        releaseCleanup.await()
                    }
                }
            }
            cores.single().endInput()
            val closing =
                try {
                    cleaning.await()
                    async(start = CoroutineStart.UNDISPATCHED) { owner.close() }.also {
                        owner.connect()
                        assertEquals(Phase.Closed, owner.state.value.phase)
                        assertFalse(it.isCompleted)
                    }
                } finally {
                    releaseCleanup.complete(Unit)
                }

            closing.await()
            owner.connect()
            assertEquals(Phase.Closed, owner.state.value.phase)
            assertEquals(1, cores.size)
        }

    @Test
    fun queuedRetryAfterExitIsIgnoredAndExplicitConnectStartsAgain() =
        foregroundTest {
            for (delivery in RetryDelivery.entries) {
                val trace = "connect -> loss -> duplicate Connect; timer delivery: $delivery"
                val dispatcher = HoldDispatches(coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
                val clock = ControlledDelays(dispatcher)
                val scope = CoroutineScope(coroutineContext + clock)
                val cores = mutableListOf<CoreReplies>()
                val owner = scope.owner(structuredTarget = null) { CoreReplies().also(cores::add) }
                owner.connect()
                owner.ready()
                assertEquals(trace, 1, cores.size)
                cores.single().endInput()
                clock.awaitDelay(500)
                assertEquals(trace, Phase.Reconnecting, owner.state.value.phase)
                owner.connect()
                owner.connect()
                assertEquals(trace, 1, cores.size)
                if (delivery == RetryDelivery.QueuedBeforeExit) {
                    dispatcher.hold = true
                    val stopping =
                        try {
                            clock.fire(500)
                            assertEquals(trace, 1, cores.size)
                            async(start = CoroutineStart.UNDISPATCHED) { owner.disconnect() }.also {
                                assertEquals(trace, Phase.Disconnecting, owner.state.value.phase)
                            }
                        } finally {
                            dispatcher.release()
                        }
                    stopping.await()
                } else {
                    owner.disconnect()
                    assertEquals(trace, Phase.Disconnected, owner.state.value.phase)
                    if (delivery == RetryDelivery.AfterExit) clock.fire(500)
                }
                yield()
                assertEquals(trace, 1, cores.size)
                assertEquals(trace, Phase.Disconnected, owner.state.value.phase)
                owner.connect()
                val replacement = owner.ready()
                if (delivery == RetryDelivery.AfterReplacement) clock.fire(500)
                yield()
                assertEquals("$trace -> explicit Connect", 2, cores.size)
                assertSame(trace, replacement, owner.state.value.phase)
                owner.close()
            }
        }

    @Test
    fun retryBudgetStopsAfterFiveScheduledRetries() =
        foregroundTest {
            val clock = ControlledDelays(coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
            val scope = CoroutineScope(coroutineContext + clock)
            val first = CoreReplies()
            var opens = 0
            val owner =
                scope.owner(structuredTarget = null) {
                    if (++opens == 1) first else throw SavedHostOpenException(SavedHostOpenException.Reason.OPEN_TIMEOUT)
                }
            owner.connect()
            owner.ready()
            first.endInput()
            val delays = listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L)
            for ((index, delay) in delays.withIndex()) {
                clock.awaitDelay(delay)
                assertEquals("loss -> retries ${delays.take(index)} -> queued $delay", Phase.Reconnecting, owner.state.value.phase)
                assertEquals("attempts before retry $delay", index + 1, opens)
                owner.connect()
                assertEquals("duplicate request before retry $delay", index + 1, opens)
                clock.fire(delay)
            }
            owner.state.first { it.phase == Phase.Failed }
            assertEquals("loss -> retries $delays -> exhausted", 6, opens)
            owner.close()
        }

    @Test
    fun cancelledOpenMustFinishBeforeReplacementAndLateResultsCannotPublish() =
        foregroundTest {
            for (result in listOf("success", "timeout", "trust failure")) {
                val trace = "ready -> loss -> retry A -> cancel -> B requested during cleanup -> late A $result -> B connect"
                val clock = ControlledDelays(coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
                val scope = CoroutineScope(coroutineContext + clock)
                val initial = CoreReplies()
                val entered = CompletableDeferred<Unit>()
                val cancelled = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val late = CoreReplies()
                var opens = 0
                val owner =
                    scope.owner(structuredTarget = null) {
                        if (++opens == 2) {
                            entered.complete(Unit)
                            try {
                                awaitCancellation()
                            } catch (_: CancellationException) {
                                cancelled.complete(Unit)
                                withContext(NonCancellable) { release.await() }
                                when (result) {
                                    "success" -> late
                                    "timeout" -> throw SavedHostOpenException(SavedHostOpenException.Reason.OPEN_TIMEOUT)
                                    else -> throw HostTrustFailure(CHANGED)
                                }
                            }
                        } else {
                            if (opens == 1) initial else CoreReplies()
                        }
                    }
                val disconnect =
                    try {
                        owner.connect()
                        owner.ready()
                        initial.endInput()
                        clock.awaitDelay(500)
                        clock.fire(500)
                        entered.await()
                        assertEquals(trace, Phase.Reconnecting, owner.state.value.phase)
                        async(start = CoroutineStart.UNDISPATCHED) { owner.disconnect() }.also {
                            cancelled.await()
                            owner.connect()
                            assertEquals(trace, 2, opens)
                            assertEquals(trace, Phase.Disconnecting, owner.state.value.phase)
                        }
                    } finally {
                        release.complete(Unit)
                    }
                disconnect.await()
                assertEquals(trace, Phase.Disconnected, owner.state.value.phase)
                assertNull("$trace: stale failure must not change trust", owner.state.value.trustFailure)
                if (result == "success") assertTrue(late.closed)
                owner.connect()
                val ready = owner.ready()
                assertEquals(trace, 3, opens)
                yield()
                assertEquals("$trace: no retry queued by A", 0, clock.count(1_000))
                assertSame(trace, ready, owner.state.value.phase)
                assertEquals(trace, 3, opens)
                owner.close()
                assertEquals(trace, Phase.Closed, owner.state.value.phase)
            }
        }

    private fun CoroutineScope.owner(
        structuredTarget: TerminalTarget? = target,
        chatDispatcher: CoroutineDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
        liveness: CoreLiveness = CoreLiveness(),
        open: suspend (Command) -> ByteStreamTransport,
    ) = ForegroundConnection(
        profileId,
        this,
        chatDispatcher,
        { DraftController(InMemoryDraftPersistence(), this, Dispatchers.Unconfined) },
        connectionFactory = { guarded ->
            CoreConnection(
                structuredTarget,
                { guarded(ForegroundConnection.Command.CORE) },
                { guarded(ForegroundConnection.Command.PiSocket("/test.sock")) },
                liveness,
            )
        },
    ) { actualId, command ->
        assertEquals(profileId, actualId)
        open(
            when (command) {
                ForegroundConnection.Command.CORE -> Command.CORE
                is ForegroundConnection.Command.PiSocket -> Command.BRIDGE
                is ForegroundConnection.Command.VerifyPiSocketPath -> error("unexpected socket verification")
            },
        )
    }

    private suspend fun ForegroundConnection.ready(): Phase.Ready = state.first { it.phase is Phase.Ready }.phase as Phase.Ready

    private fun foregroundTest(test: suspend CoroutineScope.() -> Unit) =
        runBlocking {
            withTimeout(5_000) {
                val lifetime = SupervisorJob(coroutineContext[Job])
                try {
                    test(CoroutineScope(coroutineContext + lifetime))
                } finally {
                    lifetime.cancelAndJoin()
                }
            }
        }

    private suspend fun trustFailure(operation: suspend () -> Unit): HostTrustFailure.Reason =
        try {
            operation()
            error("expected host trust failure")
        } catch (failure: HostTrustFailure) {
            failure.reason
        }

    private fun settledResponse(status: JsonObject): String {
        val settled = identity.replace("\"leaf\"}", "\"next\"}")
        return """{"kind":"settled","version":4,"requestId":"original","token":${status["token"]},"text":"done",""" +
            """"acceptedIdentity":$identity,"settledIdentity":$settled}"""
    }

    private fun identityResponse() = """{"kind":"identity","identity":$identity}"""

    private fun identityReply() = BridgeReply { identityResponse() }
}

private enum class RetryDelivery { QueuedBeforeExit, AfterExit, AfterReplacement }

@OptIn(InternalCoroutinesApi::class)
private class ControlledDelays(
    private val delegate: CoroutineDispatcher,
) : CoroutineDispatcher(),
    Delay {
    private data class Timer(
        val millis: Long,
        val run: () -> Unit,
    )

    private val timers = mutableListOf<Timer>()

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) = delegate.dispatch(context, block)

    override fun scheduleResumeAfterDelay(
        timeMillis: Long,
        continuation: CancellableContinuation<Unit>,
    ) {
        timers += Timer(timeMillis) { continuation.resume(Unit) }
    }

    override fun invokeOnTimeout(
        timeMillis: Long,
        block: Runnable,
        context: CoroutineContext,
    ): DisposableHandle {
        val timer = Timer(timeMillis) { block.run() }
        timers += timer
        return DisposableHandle { timers.remove(timer) }
    }

    suspend fun awaitDelay(millis: Long) {
        val found =
            withTimeoutOrNull(3_000) {
                while (timers.none { it.millis == millis }) yield()
                true
            }
        check(found == true) { "timed out waiting for retry delay $millis; queued=${timers.map { it.millis }}" }
    }

    fun count(millis: Long) = timers.count { it.millis == millis }

    fun fire(millis: Long) {
        val timer = timers.first { it.millis == millis }
        timers.remove(timer)
        timer.run()
    }
}

private class HoldDispatches(
    private val delegate: CoroutineDispatcher,
) : CoroutineDispatcher() {
    var hold = false
    private val queued = mutableListOf<() -> Unit>()

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        if (hold) queued += { delegate.dispatch(context, block) } else delegate.dispatch(context, block)
    }

    fun release() {
        hold = false
        queued.forEach { it() }
        queued.clear()
    }
}

private fun JsonObject.field(name: String) = getValue(name).jsonPrimitive.content

private class BridgeReply(
    private val reply: suspend (JsonObject) -> String?,
) : ByteStreamTransport {
    private lateinit var request: JsonObject
    private var done = false

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        request = Json.parseToJsonElement(source.decodeToString(offset, offset + length)).jsonObject
        return length
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (done) return -1
        done = true
        val line = reply(request) ?: return -1
        val bytes = "$line\n".encodeToByteArray()
        check(bytes.size <= length)
        bytes.copyInto(destination, offset)
        return bytes.size
    }

    override fun close() = Unit
}
