package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class CoreConnectionTest {
    private val target = TerminalTarget(TerminalId("term"))

    @Test
    fun discoveryPropagatesHostTrustFailureInsteadOfOfferingTerminalFallback() {
        val failure =
            assertThrows(HostTrustFailure::class.java) {
                discover { throw HostTrustFailure(HostTrustFailure.Reason.CHANGED) }
            }
        assertEquals(HostTrustFailure.Reason.CHANGED, failure.reason)
    }

    @Test
    fun unavailablePiBridgeStillOffersTerminalFallback() {
        assertEquals(listOf(SessionOption(target, null)), discover { throw IOException("helper unavailable") })
    }

    @Test
    fun attachedTerminalRendersCoreResizeAndOutputUntilCoreCloses() =
        runBlocking {
            withTimeout(5_000) {
                val transport = CoreReplies()
                CoreConnection(null, { transport }, { error("unexpected bridge") }).withCore { core ->
                    val closure = async(start = CoroutineStart.UNDISPATCHED) { runCatching { core.awaitClosure() }.exceptionOrNull() }
                    val rendered = mutableListOf<String>()
                    val engine =
                        object : TerminalEngine {
                            override fun output(bytes: ByteArray) {
                                rendered += bytes.decodeToString()
                            }

                            override fun remoteResize(
                                cols: UShort,
                                rows: UShort,
                            ) {
                                rendered += "$cols x $rows"
                            }
                        }
                    val terminal = TerminalAttachmentOwner(engine, core.terminal).attach(target, 80u, 24u)
                    transport.sendFrame(BinaryFrame(1u, 3u, byteArrayOf(100, 0, 30, 0)))
                    transport.sendFrame(BinaryFrame(1u, 0u, "terminal output".encodeToByteArray()))
                    transport.sendFrame(
                        BinaryFrame(1u, 2u, """{"exit_code":0,"finished_ms":17,"reason":"exited","signal":null}""".encodeToByteArray()),
                    )
                    terminal.receive()

                    assertEquals(listOf("100 x 30", "terminal output"), rendered)
                    assertEquals(
                        Json.parseToJsonElement("""{"terminal":"term","cols":80,"rows":24,"resize_notifications":true}"""),
                        transport.attachParams.await(),
                    )
                    assertFalse(core.isClosed)
                    transport.endInput()
                    assertTrue(closure.await() is CoreClosed)
                }
            }
        }

    @Test
    fun eofEndsAnActiveTerminalReaderAndClosesTransport() =
        runBlocking {
            withTimeout(5_000) {
                val transport = CoreReplies()
                val connection = CoreConnection(null, { transport }, { error("unexpected bridge") })
                connection.withCore { core ->
                    val closure = async(start = CoroutineStart.UNDISPATCHED) { runCatching { core.awaitClosure() }.exceptionOrNull() }
                    val output = CompletableDeferred<String>()
                    val engine =
                        object : TerminalEngine {
                            override fun output(bytes: ByteArray) {
                                output.complete(bytes.decodeToString())
                            }

                            override fun remoteResize(
                                cols: UShort,
                                rows: UShort,
                            ) = Unit
                        }
                    val terminal = TerminalAttachmentOwner(engine, core.terminal).attach(target, 80u, 24u)
                    val reader = async { runCatching { terminal.receive() } }
                    transport.sendFrame(BinaryFrame(1u, 0u, "before EOF".encodeToByteArray()))
                    assertEquals("before EOF", output.await())
                    assertFalse(reader.isCompleted)
                    transport.endInput()
                    assertTrue(reader.await().isFailure)
                    assertTrue(closure.await() is CoreClosed)
                    assertTrue(core.isClosed)
                }
                assertTrue(transport.closed)
            }
        }

    @Test
    fun pinnedWatcherRetainsRowsAfterEventCloseAndReplacesThemAfterResubscribe() =
        runBlocking {
            withTimeout(10_000) {
                val retryStarted = CompletableDeferred<Unit>()
                val releaseRetry = CompletableDeferred<Unit>()
                val transport =
                    CoreReplies(beforeSubscribe = { attempt ->
                        if (attempt == 2u) {
                            retryStarted.complete(Unit)
                            releaseRetry.await()
                        }
                    })
                val connection =
                    CoreConnection(
                        openCore = { transport },
                        inventorySource = ::observeCoreInventory,
                        openSocket = { throw IOException("no Pi socket") },
                    )
                connection.withCore { core ->
                    val background = CoroutineScope(coroutineContext + Job(coroutineContext.job))
                    try {
                        val client = core.sessions(background)
                        client.inventoryFreshness.first { it == InventoryFreshness.CURRENT }
                        assertEquals(listOf(target), client.sessions.value.map { it.terminal })

                        transport.closeFirstEventSubscription()
                        client.inventoryFreshness.first { it == InventoryFreshness.STALE }
                        assertEquals(listOf(target), client.sessions.value.map { it.terminal })
                        assertFalse(core.isClosed)

                        retryStarted.await()
                        transport.omitTerminal()
                        releaseRetry.complete(Unit)
                        client.inventoryFreshness.first { it == InventoryFreshness.CURRENT }
                        assertTrue(client.sessions.value.isEmpty())
                        assertFalse(core.isClosed)
                    } finally {
                        releaseRetry.complete(Unit)
                        background.cancel()
                    }
                }
            }
        }

    private fun discover(openBridge: suspend () -> ByteStreamTransport): List<SessionOption> =
        runBlocking {
            withTimeout(5_000) {
                val connection = CoreConnection(target, { CoreReplies() }, openBridge)
                var options: List<SessionOption>? = null
                connection.withCore { core -> options = core.sessions(this).sessions.value }
                checkNotNull(options)
            }
        }
}

internal class CoreReplies(
    pid: Int = 42,
    private val document: String = "null",
    private val records: (() -> List<String>)? = null,
    private val beforeSubscribe: suspend (UInt) -> Unit = {},
) : ByteStreamTransport {
    private val replies = Channel<ByteArray>(Channel.UNLIMITED)
    private val codec = BinaryFrameCodec()
    private val terminalOmitted = CompletableDeferred<Unit>()
    private var framed = false
    private var subscriptions = 0u
    val transportClosed = CompletableDeferred<Unit>()
    val attachParams = CompletableDeferred<JsonObject>()
    val closed: Boolean
        get() = transportClosed.isCompleted
    private val terminal =
        """{"address":"term","labels":{},"argv":[],"cwd":"/","state":"live","created_ms":0,"screen":"","cols":80,"rows":24,"pid":$pid}"""

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val payload =
            if (framed) {
                val frame = codec.feed(source, offset, length).single()
                if (frame.channel != 0u) {
                    if (frame.kind == CREDIT) return length
                    check(frame.kind == CLOSE && frame.channel in FIRST_EVENT_CHANNEL until (FIRST_EVENT_CHANNEL + subscriptions)) {
                        "unexpected Core channel frame: ${frame.channel}/${frame.kind}"
                    }
                    replies.trySend(codec.encode(BinaryFrame(frame.channel, CLOSE, byteArrayOf())))
                    return length
                }
                frame.payload.decodeToString()
            } else {
                source.decodeToString(offset, offset + length)
            }
        val request = Json.parseToJsonElement(payload).jsonObject
        val requestedFraming =
            request["params"]
                ?.jsonObject
                ?.get("framed")
                ?.jsonPrimitive
                ?.content == "true"
        val result =
            when (request.getValue("method").jsonPrimitive.content) {
                "hello" -> {
                    """{"generation":1,"framed":$requestedFraming,"version":"0.1.23","core":{"id":"c1","name":"n1"},"methods":[],"features":[]}"""
                }

                "terminal.list" -> {
                    val listed = if (terminalOmitted.isCompleted) "" else records?.invoke()?.joinToString(",") ?: terminal
                    """{"terminals":[$listed],"hidden_finished":0,"machines":[]}"""
                }

                "terminal.get" -> {
                    val address =
                        request["params"]
                            ?.jsonObject
                            ?.get("terminal")
                            ?.jsonPrimitive
                            ?.content
                    records?.invoke()?.single {
                        Json
                            .parseToJsonElement(it)
                            .jsonObject["address"]
                            ?.jsonPrimitive
                            ?.content == address
                    }
                        ?: terminal
                }

                "doc.get" -> {
                    """{"value":$document,"version":0}"""
                }

                "events.subscribe" -> {
                    check(framed)
                    val channel = FIRST_EVENT_CHANNEL + subscriptions++
                    beforeSubscribe(subscriptions)
                    """{"seq":0,"terminals":[],"channel":$channel}"""
                }

                "terminal.attach" -> {
                    attachParams.complete(request.getValue("params").jsonObject)
                    """{"automatic_input":false,"channel":1,"resize_notifications":true,"terminal":$terminal}"""
                }

                else -> {
                    error("unexpected Core request: $request")
                }
            }
        val reply = """{"jsonrpc":"2.0","id":${request.getValue("id")},"result":$result}"""
        val encoded =
            if (framed) {
                codec.encode(BinaryFrame(0u, 0u, reply.encodeToByteArray()))
            } else {
                (reply + "\n").encodeToByteArray()
            }
        framed = framed || requestedFraming
        replies.trySend(encoded)
        return length
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val reply = replies.receiveCatching().getOrNull() ?: return -1
        check(reply.size <= length)
        reply.copyInto(destination, offset)
        return reply.size
    }

    suspend fun sendFrame(frame: BinaryFrame) = replies.send(codec.encode(frame))

    suspend fun closeFirstEventSubscription() =
        sendFrame(BinaryFrame(FIRST_EVENT_CHANNEL, CLOSE, """{"reason":"subscription_closed"}""".encodeToByteArray()))

    fun omitTerminal() {
        terminalOmitted.complete(Unit)
    }

    fun endInput() {
        replies.close()
    }

    override fun close() {
        endInput()
        transportClosed.complete(Unit)
    }

    private companion object {
        const val FIRST_EVENT_CHANNEL = 7u
        const val CREDIT: UByte = 1u
        const val CLOSE: UByte = 2u
    }
}
