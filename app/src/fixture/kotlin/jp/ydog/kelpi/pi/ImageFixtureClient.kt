package jp.ydog.kelpi.pi

import jp.ydog.kelpi.terminal.TerminalImage
import jp.ydog.kelpi.terminal.TerminalImageResult
import jp.ydog.kelpi.terminal.TerminalImageTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.util.UUID

internal class ImageFixtureClient(
    port: Int,
    private val terminal: String,
) {
    private val address = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port)

    init {
        require(port > 0 && terminal.isNotBlank())
    }

    suspend fun discover(): TerminalImageTarget? =
        readAttachment()?.let { pinned ->
            val mutex = Mutex()
            var previousAttempt: TerminalImageResult? = null
            TerminalImageTarget { image, caption, admit ->
                if (!mutex.tryLock()) {
                    TerminalImageResult.NotSent
                } else {
                    try {
                        when (previousAttempt) {
                            TerminalImageResult.DeliveryUnknown -> {
                                TerminalImageResult.DeliveryUnknown
                            }

                            TerminalImageResult.Sent -> {
                                TerminalImageResult.NotSent
                            }

                            TerminalImageResult.NotSent, null -> {
                                submit(pinned, image, caption, admit) {
                                    previousAttempt = TerminalImageResult.DeliveryUnknown
                                }.also { if (it == TerminalImageResult.Sent) previousAttempt = it }
                            }
                        }
                    } finally {
                        mutex.unlock()
                    }
                }
            }
        }

    private suspend fun readAttachment(): Attachment? =
        wireResult {
            withTimeoutOrNull(DISCOVERY_MS) {
                SocketChannel.open().use { channel ->
                    runInterruptible(Dispatchers.IO) {
                        channel.connect(address)
                        val wire = Wire(channel)
                        wire.write(frame("identity"))
                        val reply = wire.read()
                        reply.requireRecord("identity")
                        require(reply.fixtureString("bridge") == "kelpi-streamlocal-v1" && reply.fixtureString("terminal") == terminal)
                        // #244 advertises this exact schema only while Pi owns the foreground and can accept an image.
                        require(reply.objectField("capabilities")[IMAGE_OP] == JsonPrimitive(IMAGE_OP))
                        Attachment(reply.readIdentity("identity"), reply.uuid("attachPermit"))
                    }
                }
            }
        }

    private suspend fun submit(
        pinned: Attachment,
        image: TerminalImage,
        caption: String,
        admit: () -> Boolean,
        markAttempted: () -> Unit,
    ): TerminalImageResult {
        if (caption.length > CAPTION_BYTES || !Charsets.UTF_8.newEncoder().canEncode(caption) ||
            caption.encodeToByteArray().size > CAPTION_BYTES
        ) {
            return TerminalImageResult.NotSent
        }
        val fresh = readAttachment()?.takeIf { it.identity == pinned.identity } ?: return TerminalImageResult.NotSent
        val binding = Binding(UUID.randomUUID().toString(), UUID.randomUUID().toString())
        var mayHaveWritten = false
        val settled =
            wireResult {
                SocketChannel.open().use { channel ->
                    val wire = Wire(channel)
                    val submitted =
                        withTimeoutOrNull(PREPARE_MS) {
                            val confirmation =
                                runInterruptible(Dispatchers.IO) {
                                    channel.connect(address)
                                    wire.write(
                                        frame("image-prepare-v1") {
                                            put("terminal", terminal)
                                            put("expected", pinned.identity)
                                            put("attachPermit", fresh.permit)
                                        },
                                    )
                                    val prepared = wire.read()
                                    prepared.requireRecord("image-prepared")
                                    prepared.uuid("confirmation")
                                }
                            val payload =
                                frame(IMAGE_OP) {
                                    put("confirmation", confirmation)
                                    put("requestId", binding.requestId)
                                    put("token", binding.token)
                                    put("png", image.pngBase64)
                                    if (caption.isNotEmpty()) put("caption", caption)
                                }
                            runInterruptible(Dispatchers.IO) {
                                // The claim is the linearization point: after it wins, a write may already be in flight.
                                if (!admit()) return@runInterruptible false
                                mayHaveWritten = true
                                markAttempted()
                                wire.write(payload)
                                true
                            }
                        }
                    if (submitted != true) return@use false
                    withTimeoutOrNull(SETTLE_MS) {
                        runInterruptible(Dispatchers.IO) { wire.requireSettlement(binding, pinned.identity) }
                        true
                    } == true
                }
            }
        return when {
            settled == true -> TerminalImageResult.Sent
            mayHaveWritten -> TerminalImageResult.DeliveryUnknown
            else -> TerminalImageResult.NotSent
        }
    }
}

private const val VERSION = 4
private const val IMAGE_OP = "image-prompt-v1"
private const val CAPTION_BYTES = 1_024
private const val REQUEST_BYTES = 64 * 1_024
private const val REPLY_BYTES = 6 * REQUEST_BYTES + 4_096
private const val DISCOVERY_MS = 5_000L
private const val PREPARE_MS = 30_000L
private const val SETTLE_MS = 30_000L

private data class Attachment(
    val identity: JsonObject,
    val permit: String,
)

private data class Binding(
    val requestId: String,
    val token: String,
) {
    fun verify(reply: JsonObject) {
        require(reply["version"] == JsonPrimitive(VERSION))
        require(reply.fixtureString("requestId") == requestId && reply.fixtureString("token") == token)
    }
}

private class Wire(
    channel: SocketChannel,
) {
    private val input = BufferedInputStream(Channels.newInputStream(channel))
    private val output = Channels.newOutputStream(channel)

    fun write(frame: ByteArray) = output.write(frame)

    fun read(): JsonObject {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            require(next >= 0) { "Incomplete fixture reply" }
            if (next == '\n'.code) break
            require(bytes.size() < REPLY_BYTES)
            bytes.write(next)
        }
        val line =
            Charsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(bytes.toByteArray()))
                .toString()
        val reply = Json.parseToJsonElement(line) as? JsonObject
        require(reply != null && reply.toString() == line)
        return reply
    }

    fun requireSettlement(
        binding: Binding,
        original: JsonObject,
    ) {
        val accepted = read()
        accepted.requireRecord("accepted")
        binding.verify(accepted)
        val userEntry = accepted.fixtureString("userEntryId")
        require(JsonPrimitive(userEntry) != original["leafId"])
        val streamed = StringBuilder()
        while (true) {
            val reply = read()
            binding.verify(reply)
            when (reply.fixtureString("kind")) {
                "delta" -> {
                    val delta = reply.fixtureString("text")
                    require(delta.length <= REQUEST_BYTES - streamed.length)
                    streamed.append(delta)
                }

                "settled" -> {
                    require(reply.readIdentity("acceptedIdentity") == original)
                    val settled = reply.readIdentity("settledIdentity")
                    require(settled - "leafId" == original - "leafId")
                    val leaf = settled.fixtureString("leafId")
                    require(JsonPrimitive(leaf) != original["leafId"] && leaf != userEntry)
                    val image = reply.objectField("image")
                    require(image.fixtureString("userEntryId") == userEntry)
                    val assistantEntry = image.fixtureString("assistantEntryId")
                    require(assistantEntry != userEntry && JsonPrimitive(assistantEntry) != original["leafId"])
                    val text = (reply["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                    require(text != null && text.length <= REQUEST_BYTES && text.startsWith(streamed))
                    return
                }

                else -> {
                    throw IllegalArgumentException("Unexpected fixture reply")
                }
            }
        }
    }
}

private fun frame(
    operation: String,
    fields: JsonObjectBuilder.() -> Unit = {},
): ByteArray =
    buildJsonObject {
        put("op", operation)
        put("version", VERSION)
        fields()
    }.toString().plus("\n").encodeToByteArray().also { require(it.size <= REQUEST_BYTES) }

private inline fun <T> wireResult(block: () -> T): T? =
    try {
        block()
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

private fun JsonObject.requireRecord(kind: String) {
    require(this["version"] == JsonPrimitive(VERSION) && this["kind"] == JsonPrimitive(kind))
}

private fun JsonObject.objectField(key: String): JsonObject = requireNotNull(this[key] as? JsonObject)

private fun JsonObject.fixtureString(key: String): String =
    requireNotNull((this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotEmpty() })

private fun JsonObject.uuid(key: String): String =
    fixtureString(key).also {
        val uuid = UUID.fromString(it)
        require(uuid.toString() == it && uuid.version() == 4 && uuid.variant() == 2)
    }

private fun JsonObject.readIdentity(key: String): JsonObject =
    objectField(key).also { identity ->
        require(identity.keys == setOf("pid", "startTicks", "sessionId", "leafId"))
        val pid = (identity["pid"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
        require(pid != null && pid > 0 && identity["pid"] == JsonPrimitive(pid))
        val start = identity.fixtureString("startTicks")
        require(start.all { it in '0'..'9' })
        identity.fixtureString("sessionId")
        if (identity["leafId"] != JsonNull) identity.fixtureString("leafId")
    }
