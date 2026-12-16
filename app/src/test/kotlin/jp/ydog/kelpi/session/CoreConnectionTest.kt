package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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

    private fun discover(openBridge: suspend () -> ByteStreamTransport): List<SessionOption> =
        runBlocking {
            withTimeout(5_000) {
                val connection = CoreConnection(target, { error("Core already open") }, openBridge)
                val core = HerdrSession.connect(CoreReplies())
                try {
                    connection.sessions(core, this).sessions.value
                } finally {
                    core.close()
                }
            }
        }
}

private class CoreReplies : ByteStreamTransport {
    private val replies = Channel<ByteArray>(Channel.UNLIMITED)
    private val terminal =
        """{"address":"term","labels":{},"argv":[],"cwd":"/","state":"live","created_ms":0,"screen":"","cols":80,"rows":24,"pid":42}"""

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val request = Json.parseToJsonElement(source.decodeToString(offset, offset + length)).jsonObject
        val result =
            when (request.getValue("method").jsonPrimitive.content) {
                "hello" ->
                    """{"generation":1,"framed":false,"version":"0.1.23","core":{"id":"c1","name":"n1"},"methods":[],"features":[]}"""
                "terminal.list" -> """{"terminals":[$terminal],"hidden_finished":0,"machines":[]}"""
                "terminal.get" -> terminal
                else -> error("unexpected Core request: $request")
            }
        val reply = """{"jsonrpc":"2.0","id":${request.getValue("id")},"result":$result}"""
        replies.send((reply + "\n").encodeToByteArray())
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

    override fun close() {
        replies.close()
    }
}
