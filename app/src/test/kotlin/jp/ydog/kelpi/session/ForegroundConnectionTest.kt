package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.session.ForegroundConnection.Command
import jp.ydog.kelpi.session.ForegroundConnection.Phase
import jp.ydog.kelpi.transport.HostTrustFailure
import jp.ydog.kelpi.transport.HostTrustFailure.Reason.CHANGED
import jp.ydog.kelpi.transport.HostTrustFailure.Reason.UNKNOWN
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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

class ForegroundConnectionTest {
    private val profileId = UUID.randomUUID()
    private val profile = HostProfile("test.invalid", 22, "test", byteArrayOf(1), byteArrayOf(2))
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
            assertNull(client.currentRun.value)
            assertEquals(CHANGED, trustFailure { client.send(session, request, "prompt") })
            assertEquals(CHANGED, trustFailure { client.reconnect() })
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
            val session =
                checkNotNull(
                    client.sessions.value
                        .single()
                        .chat,
                )
            val text = " original prompt\n "
            assertEquals(SendOutcome.Unknown, client.send(session, request, text))
            val original = ChatRun.Interrupted(session, request, ChatText(""))
            assertEquals(original, client.currentRun.value)
            assertEquals(text, messages.last().field("text"))

            bridgeTrusted = false
            assertEquals(CHANGED, trustFailure { client.reconnect() })
            assertEquals(original, client.currentRun.value)
            assertEquals(CHANGED, trustFailure { client.send(session, RequestId("different"), "new prompt") })
            coreTrusted = false
            assertFalse(owner.retryTrust())
            assertEquals(CHANGED, owner.state.value.trustFailure)

            coreTrusted = true
            bridgeTrusted = true
            assertTrue(owner.retryTrust())
            assertTrue(probe.closed)
            assertSame(client, owner.ready().client)
            assertNull(owner.state.value.trustFailure)
            assertEquals(original, client.currentRun.value)
            assertEquals(listOf("identity", "prompt-v4"), messages.map { it.field("op") })

            client.reconnect()
            assertEquals(ChatRun.Settled(session, request, ChatText("done"), TextCompleteness.Unknown), client.currentRun.value)
            assertEquals(listOf("identity", "prompt-v4", "status"), messages.map { it.field("op") })
            assertEquals(messages[1]["token"], messages[2]["token"])
            owner.disconnect()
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
                        Command.CORE -> CoreReplies().also(cores::add)
                        Command.BRIDGE ->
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
            assertEquals(ChatRun.Interrupted(session, request, ChatText("")), client.currentRun.value)

            owner.connect()
            owner.ready()
            owner.close()
            owner.connect()
            assertEquals(Phase.Closed, owner.state.value.phase)
            assertTrue(cores.all(CoreReplies::closed))
            assertEquals(listOf("identity", "prompt-v4", "identity"), messages)
        }

    @Test
    fun coreEofInterruptsTheOldClientAndAllowsExplicitFreshConnectWithoutReplay() =
        foregroundTest {
            val messages = mutableListOf<String>()
            val sent = CompletableDeferred<Unit>()
            val cleaning = CompletableDeferred<Unit>()
            val releaseCleanup = CompletableDeferred<Unit>()
            val cores = mutableListOf<CoreReplies>()
            val owner =
                owner { command ->
                    when (command) {
                        Command.CORE -> CoreReplies().also(cores::add)
                        Command.BRIDGE ->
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

            owner.connect()
            val ready = owner.ready()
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
                assertTrue(ready.core.isClosed)
                val phase = withTimeoutOrNull(3_000) { owner.state.first { it.phase != ready }.phase }
                assertEquals("phase after SDK closed Core", Phase.Disconnecting, phase ?: owner.state.value.phase)
                cleaning.await()
                owner.connect()
                assertEquals(1, cores.size)
            } finally {
                releaseCleanup.complete(Unit)
            }

            owner.state.first { it.phase == Phase.Failed }
            assertEquals(SendOutcome.Unknown, result.await())
            assertEquals(ChatRun.Interrupted(session, request, ChatText("")), client.currentRun.value)
            assertEquals(1, cores.size)
            assertEquals(listOf("identity", "prompt-v4"), messages)

            owner.connect()
            val fresh = owner.ready()
            assertEquals(2, cores.size)
            assertFalse(fresh.core.isClosed)
            assertNull(fresh.client.currentRun.value)
            assertEquals(listOf("identity", "prompt-v4", "identity"), messages)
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

    private fun CoroutineScope.owner(
        structuredTarget: TerminalTarget? = target,
        open: suspend (Command) -> ByteStreamTransport,
    ) = ForegroundConnection(profileId, profile, this, structuredTarget) { actualProfile, command ->
        assertSame(profile, actualProfile)
        open(command)
    }

    private suspend fun ForegroundConnection.ready(): Phase.Ready = state.first { it.phase is Phase.Ready }.phase as Phase.Ready

    private fun foregroundTest(test: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(5_000, test) }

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
