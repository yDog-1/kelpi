package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import java.io.ByteArrayOutputStream

internal const val LIST = "terminal.list"
internal const val DOCUMENT = "doc.get"

internal class FramedPeer : ByteStreamTransport {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val outgoing = Channel<BinaryFrame>(Channel.UNLIMITED)
    private val hello = ByteArrayOutputStream()
    private val codec = BinaryFrameCodec()
    private var framed = false
    private var rest = ByteArray(0)

    suspend fun connect(): HerdrSession = HerdrSession.connect(this, framed = true)

    suspend fun subscribe() {
        val request = request("events.subscribe")
        assertEquals(JsonObject(emptyMap()), request["params"])
        result(request, """{"seq":0,"terminals":[],"channel":$EVENT_CHANNEL}""")
    }

    suspend fun initial(
        list: String,
        document: String,
    ) {
        val answers = mutableMapOf(LIST to list, DOCUMENT to documentResult(document))
        repeat(2) {
            val read = request()
            result(read, checkNotNull(answers.remove(read.method)))
        }
    }

    suspend fun request(expected: String? = null): JsonObject {
        val frame = frame(0u, DATA)
        val request = Json.parseToJsonElement(frame.payload.decodeToString()).jsonObject
        if (expected != null) assertEquals(expected, request.method)
        if (request.method == DOCUMENT) {
            assertEquals(
                "herdr-app",
                request["params"]
                    ?.jsonObject
                    ?.get("name")
                    ?.jsonPrimitive
                    ?.content,
            )
        }
        return request
    }

    fun result(
        request: JsonObject,
        result: String,
    ) = reply(request, "\"result\":$result")

    fun error(request: JsonObject) = reply(request, """"error":{"code":-32603,"message":"scripted read failure"}""")

    private fun reply(
        request: JsonObject,
        field: String,
    ) {
        send(0u, DATA, """{"jsonrpc":"2.0","id":${request.getValue("id")},$field}""")
    }

    private var seq = 0

    suspend fun event(
        type: String,
        fields: String,
    ) = notice("event", """{"seq":${++seq},"type":"$type",$fields}""")

    suspend fun notice(
        method: String,
        params: String,
    ) {
        send(EVENT_CHANNEL, DATA, """{"jsonrpc":"2.0","method":"$method","params":$params}""" + "\n")
        frame(EVENT_CHANNEL, CREDIT)
    }

    suspend fun unexpectedRequest(): String? = withTimeoutOrNull(150) { request().method }

    suspend fun awaitRetirement() {
        val close = frame(EVENT_CHANNEL, CLOSE)
        assertEquals(0, close.payload.size)
    }

    fun acknowledgeRetirement() = send(EVENT_CHANNEL, CLOSE)

    fun closeSubscriptionFromCore() = send(EVENT_CHANNEL, CLOSE, """{"reason":"subscription_closed"}""")

    private suspend fun frame(
        channel: UInt,
        kind: UByte,
    ): BinaryFrame {
        while (true) {
            val next = outgoing.receive()
            if (next.channel == channel && next.kind == kind) return next
            check(next.kind == CREDIT) { "Unexpected client frame: ${next.channel}/${next.kind}" }
        }
    }

    private fun send(
        channel: UInt,
        kind: UByte,
        payload: String = "",
    ) {
        incoming.trySend(BinaryFrameCodec().encode(BinaryFrame(channel, kind, payload.encodeToByteArray()))).getOrThrow()
    }

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (length == 0) return 0
        if (rest.isEmpty()) rest = incoming.receiveCatching().getOrNull() ?: return -1
        val count = minOf(length, rest.size)
        rest.copyInto(destination, offset, 0, count)
        rest = rest.copyOfRange(count, rest.size)
        return count
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (framed) {
            for (frame in codec.feed(source, offset, length)) outgoing.send(frame)
        } else {
            hello.write(source, offset, length)
            val line = hello.toString(Charsets.UTF_8)
            if (line.endsWith('\n')) {
                val request = Json.parseToJsonElement(line).jsonObject
                assertEquals("hello", request.method)
                framed = true
                val result =
                    """{"generation":1,"framed":true,"version":"0.1.23", """ +
                        """"core":{"id":"c1","name":"n1"},"methods":[],"features":[]}"""
                incoming.send("""{"jsonrpc":"2.0","id":${request.getValue("id")},"result":$result}""".plus("\n").encodeToByteArray())
            }
        }
        return length
    }

    override fun close() {
        incoming.close()
    }
}

private const val EVENT_CHANNEL = 7u
private const val DATA: UByte = 0u
private const val CREDIT: UByte = 1u
private const val CLOSE: UByte = 2u
internal val JsonObject.method: String get() = getValue("method").jsonPrimitive.content

internal fun documentResult(value: String): String = """{"value":$value,"version":1}"""

internal fun inventory(vararg records: String): String = """{"terminals":[${records.joinToString()}],"machines":[],"hidden_finished":0}"""

internal fun terminal(
    address: String,
    state: String = "live",
): String =
    """{"address":"$address","state":"$state","labels":{"herdr.space":"work","herdr.tab":"tab"},""" +
        """"argv":["sh"],"cwd":"/tmp","created_ms":0,"screen":"","cols":80,"rows":24}"""

internal fun document(
    name: String,
    address: String,
): String =
    """{"spaces":[{"id":"work","name":"$name","tabs":[{"id":"tab","name":"Tab",""" +
        """"root":{"id":"pane","type":"block","content":{"terminal":"$address"}}}]}]}"""
