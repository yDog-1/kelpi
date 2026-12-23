package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class DynamicCoreSessionsTest {
    @Test
    fun discoversDirectAndForegroundPiProcesses() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 50, 51)))
            withSessions(core, setOf(42, 51)) { client ->
                val options = resolved(client)
                assertEquals(live("t1", 42), options[0].chat)
                assertEquals(live("t2", 51), options[1].chat)
            }
        }

    @Test
    fun localTerminalIdContainingLettersBinds() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1b", 42)))
            withSessions(core, setOf(42)) { client ->
                assertEquals(live("t1b", 42), resolved(client).single().chat)
            }
        }

    @Test
    fun remoteAndInvalidTerminalsAreNotBound() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("peer/t1", 42), record("t2", 0)))
            withSessions(core, setOf(42)) { client ->
                assertEquals(
                    listOf(ChatUnavailableReason.REMOTE_MACHINE, ChatUnavailableReason.INVALID_BINDING),
                    resolved(client).map { it.chatUnavailableReason },
                )
            }
        }

    @Test
    fun sharedPidAndMultipleAttachmentsAreAmbiguous() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42), record("t2", 42), record("t3", 50, 51)))
            withSessions(core, setOf(42, 50, 51)) { client ->
                assertEquals(List(3) { ChatUnavailableReason.AMBIGUOUS }, resolved(client).map { it.chatUnavailableReason })
            }
        }

    @Test
    fun competingTimeoutBlocksAValidCandidate() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 50, 51)))
            withSessions(core, setOf(50, 51), openDelay = { if (it == 51) delay(6_000) }) { client ->
                val option = resolved(client).single()
                assertNull(option.chat)
                assertEquals(ChatUnavailableReason.AMBIGUOUS, option.chatUnavailableReason)
            }
        }

    @Test
    fun foregroundCandidateRequestsForegroundCheckOnPrompt() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 50, 51)))
            val writes = mutableListOf<String>()
            withSessions(core, setOf(51), writes = writes) { client ->
                val session = checkNotNull(resolved(client).single().chat)
                assertEquals(SendOutcome.Unknown, client.send(session, RequestId("request"), "hello"))
                val prompt = Json.parseToJsonElement(promptWrites(writes).single()).jsonObject
                assertEquals("true", prompt.getValue("requireForeground").jsonPrimitive.content)
            }
        }

    @Test
    fun competingMismatchedIdentityBlocksAValidCandidate() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 50, 51)))
            withSessions(core, setOf(50, 51), identityPid = { if (it == 51) 999 else it }) { client ->
                val option = resolved(client).single()
                assertNull(option.chat)
                assertEquals(ChatUnavailableReason.INVALID_BINDING, option.chatUnavailableReason)
            }
        }

    @Test
    fun sendRevalidatesAndRejectsAnOldProcessIdentity() =
        runBlocking {
            val core = DiscoveryCore(listOf(record("t1", 42)))
            val available = mutableSetOf(42)
            val writes = mutableListOf<String>()
            withSessions(core, available, writes = writes) { client ->
                val session = checkNotNull(resolved(client).single().chat)
                core.records = listOf(record("t1", 43))
                available.add(43)
                assertEquals(SendOutcome.Stale, client.send(session, RequestId("request"), "hello"))
                assertEquals(emptyList<String>(), promptWrites(writes))
                assertNull(client.currentRun.value)
                assertEquals(
                    live("t1", 43),
                    client.sessions.value
                        .single()
                        .chat,
                )
            }
        }

    @Test
    fun sendPropagatesTrustFailureDuringRevalidation() =
        runBlocking {
            for (reason in HostTrustFailure.Reason.entries) {
                val core = DiscoveryCore(listOf(record("t1", 42)))
                var blocked = false
                val writes = mutableListOf<String>()
                withSessions(core, setOf(42), writes, { if (blocked) throw HostTrustFailure(reason) }) { client ->
                    val session = checkNotNull(resolved(client).single().chat)
                    blocked = true
                    try {
                        client.send(session, RequestId("request"), "hello")
                        fail("Expected host trust failure")
                    } catch (failure: HostTrustFailure) {
                        assertEquals(reason, failure.reason)
                    }
                    assertEquals(
                        ChatUnavailableReason.CHECKING,
                        client.sessions.value
                            .single()
                            .chatUnavailableReason,
                    )
                    assertNull(client.currentRun.value)
                    assertEquals(emptyList<String>(), promptWrites(writes))
                }
            }
        }

    private suspend fun CoroutineScope.withSessions(
        core: DiscoveryCore,
        available: Set<Int>,
        writes: MutableList<String> = mutableListOf(),
        beforeOpen: () -> Unit = {},
        identityPid: (Int) -> Int = { it },
        openDelay: suspend (Int) -> Unit = {},
        test: suspend (SessionClient) -> Unit,
    ) {
        val background = CoroutineScope(coroutineContext + kotlinx.coroutines.Job(coroutineContext[kotlinx.coroutines.Job]))
        try {
            withTimeout(12_000) {
                CoreConnection({ core }) { pid ->
                    beforeOpen()
                    openDelay(pid)
                    if (pid !in available) throw IOException("no socket")
                    IdentityReply(identityPid(pid), writes)
                }.withCore { connected -> test(connected.sessions(background)) }
            }
        } finally {
            background.cancel()
        }
    }

    private fun promptWrites(writes: List<String>): List<String> =
        writes.filter {
            Json
                .parseToJsonElement(it)
                .jsonObject["op"]
                ?.jsonPrimitive
                ?.content == "prompt-v4"
        }

    private suspend fun resolved(client: SessionClient): List<SessionOption> =
        client.sessions.first { options ->
            options.isNotEmpty() &&
                options.none { it.chatUnavailableReason == ChatUnavailableReason.CHECKING }
        }

    private fun live(
        terminal: String,
        pid: Int,
    ) = LiveSession(TerminalTarget(TerminalId(terminal)), PiProcess(pid, "100"), PiSessionId("pi-$pid"), BranchLeafId("leaf"))

    private fun record(
        address: String,
        pid: Int,
        foreground: Int? = null,
    ): String {
        val fg = foreground?.let { ",\"foreground\":{\"pid\":$it,\"name\":\"pi\",\"argv\":[],\"cwd\":\"/\"}" }.orEmpty()
        return """{"address":"$address","labels":{},"argv":[],"cwd":"/","state":"live","created_ms":0,"screen":"",""" +
            """"cols":80,"rows":24,"pid":$pid$fg}"""
    }
}

private class DiscoveryCore(
    var records: List<String>,
) : ByteStreamTransport {
    private val replies = Channel<ByteArray>(Channel.UNLIMITED)
    private val codec = BinaryFrameCodec()
    private var framed = false

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val payload =
            if (framed) {
                codec
                    .feed(source, offset, length)
                    .single()
                    .payload
                    .decodeToString()
            } else {
                source.decodeToString(
                    offset,
                    offset + length,
                )
            }
        val request = Json.parseToJsonElement(payload).jsonObject
        val method = request.getValue("method").jsonPrimitive.content
        val result =
            when (method) {
                "hello" -> {
                    """{"generation":1,"framed":true,"version":"0.1.23","core":{"id":"c1","name":"n1"},"methods":[],"features":[]}"""
                }

                "terminal.list" -> {
                    """{"terminals":[${records.joinToString(",")}],"hidden_finished":0,"machines":[]}"""
                }

                "terminal.get" -> {
                    val target =
                        request
                            .getValue("params")
                            .jsonObject
                            .getValue("terminal")
                            .jsonPrimitive.content
                    records.single {
                        Json
                            .parseToJsonElement(it)
                            .jsonObject
                            .getValue("address")
                            .jsonPrimitive.content == target
                    }
                }

                else -> {
                    error("unexpected request: $method")
                }
            }
        val reply = """{"jsonrpc":"2.0","id":${request.getValue("id")},"result":$result}"""
        replies.send(if (framed) codec.encode(BinaryFrame(0u, 0u, reply.encodeToByteArray())) else (reply + "\n").encodeToByteArray())
        framed = true
        return length
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val bytes = replies.receiveCatching().getOrNull() ?: return -1
        bytes.copyInto(destination, offset)
        return bytes.size
    }

    override fun close() {
        replies.close()
    }
}

private class IdentityReply(
    pid: Int,
    private val writes: MutableList<String>,
) : ByteStreamTransport {
    private val bytes =
        (
            """{"kind":"identity","bridge":"kelpi-streamlocal-v1","version":4,""" +
                """"identity":{"pid":$pid,"startTicks":"100","sessionId":"pi-$pid","leafId":"leaf"}}""" +
                "\n"
        ).encodeToByteArray()
    private var index = 0

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        writes.add(source.decodeToString(offset, offset + length).trim())
        val request = Json.parseToJsonElement(source.decodeToString(offset, offset + length).trim())
        if (request.jsonObject["op"]?.jsonPrimitive?.content == "identity") {
            assertEquals(Json.parseToJsonElement("""{"op":"identity","version":4}"""), request)
        }
        return length
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (index == bytes.size) return -1
        val count = minOf(length, bytes.size - index)
        bytes.copyInto(destination, offset, index, index + count)
        index += count
        return count
    }

    override fun close() = Unit
}
