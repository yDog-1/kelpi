package jp.ydog.kelpi.pi

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.session.BranchLeafId
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.terminal.TerminalImage
import jp.ydog.kelpi.terminal.TerminalImageResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class PiImageInputTest {
    private val selected = LiveSession(TerminalTarget(TerminalId("t1")), PiProcess(12, "345"), PiSessionId("session"), BranchLeafId("old"))
    private val permit = "00345678-1234-4123-8123-123456789abc"
    private val confirmation = "12345678-1234-4123-8123-123456789abc"
    private val imageOp = PiOperation.Image.wireName
    private val attachment =
        PiAttachment(
            selected,
            permit,
            true,
            PiCapabilityMetadata.Present(
                JsonObject(
                    mapOf(imageOp to JsonPrimitive(imageOp)),
                ),
            ),
        )
    private val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
    private val image = checkNotNull(TerminalImage.read(Base64.getDecoder().decode(png).inputStream(), fixture = false))

    @Test
    fun onlyExactVersionedCapabilityFromPinnedProductionIdentityQualifies() {
        assertTrue(attachment.supportsImage(selected))
        assertFalse(attachment.copy(permit = null).supportsImage(selected))
        assertFalse(attachment.copy(production = false).supportsImage(selected))
        assertFalse(attachment.copy(capabilities = PiCapabilityMetadata.Absent).supportsImage(selected))
        assertFalse(
            attachment
                .copy(capabilities = PiCapabilityMetadata.Present(JsonObject(mapOf(imageOp to JsonPrimitive(true)))))
                .supportsImage(selected),
        )
        assertFalse(
            attachment
                .copy(capabilities = PiCapabilityMetadata.Present(JsonObject(mapOf(imageOp to JsonPrimitive("wrong")))))
                .supportsImage(selected),
        )
        assertFalse(attachment.supportsImage(selected.copy(leaf = BranchLeafId("new"))))
    }

    @Test
    fun sameChannelUsesExactIdentityAndConfirmationAndRequiresAttributedSettlement() =
        runBlocking {
            val wire = Peer()
            val result =
                submitPiImage(attachment, image, "Caption 日本語", { wire }) {
                    assertEquals(listOf("image-prepare-v1"), wire.operations)
                    true
                }
            assertEquals(TerminalImageResult.Sent, result)
            val (prepare, prompt) = wire.sent
            assertEquals(selected.terminal.id.value, prepare.string("terminal"))
            assertEquals(identity(selected), prepare["expected"])
            assertEquals(permit, prepare.string("attachPermit"))
            assertFalse("png" in prepare || "caption" in prepare)
            assertEquals(confirmation, prompt.string("confirmation"))
            assertEquals(png, prompt.string("png"))
            assertEquals("Caption 日本語", prompt.string("caption"))
            assertEquals(listOf("image-prepare-v1", imageOp), wire.operations)
            assertTrue(wire.closed)
        }

    @Test
    fun cancelledAdmissionClosesPreparedChannelWithoutSendingImage() =
        runBlocking {
            val wire = Peer()
            assertEquals(TerminalImageResult.NotSent, submitPiImage(attachment, image, "", { wire }) { false })
            assertEquals(listOf("image-prepare-v1"), wire.operations)
            assertTrue(wire.closed)
        }

    @Test
    fun receiptLossAndWrongBindingNeverReplay() =
        runBlocking {
            val lost = Peer(loseReceipt = true)
            val wrong = Peer(wrongBinding = true)
            for (wire in listOf(lost, wrong)) {
                var opens = 0
                val result =
                    submitPiImage(attachment, image, "", {
                        check(++opens == 1)
                        wire
                    }) { true }
                assertEquals(TerminalImageResult.DeliveryUnknown, result)
                assertEquals(listOf("image-prepare-v1", imageOp), wire.operations)
                assertTrue(wire.closed)
            }
        }

    private inner class Peer(
        val loseReceipt: Boolean = false,
        val wrongBinding: Boolean = false,
    ) : ByteStreamTransport {
        val sent = mutableListOf<JsonObject>()
        val operations get() = sent.map { it.string("op") }
        var closed = false
        private var output = byteArrayOf()
        private var cursor = 0

        override suspend fun read(
            destination: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (cursor == output.size) return -1
            val size = minOf(length, output.size - cursor, 37)
            output.copyInto(destination, offset, cursor, cursor + size)
            cursor += size
            return size
        }

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            check(cursor == output.size && !closed)
            val frame = Json.parseToJsonElement(source.decodeToString(offset, offset + length)) as JsonObject
            sent += frame
            output =
                when (frame.string("op")) {
                    "image-prepare-v1" -> {
                        """{"kind":"image-prepared","version":4,"confirmation":"$confirmation"}""".plus("\n").encodeToByteArray()
                    }

                    imageOp -> {
                        fun reply(
                            kind: String,
                            fields: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
                        ): String =
                            buildJsonObject {
                                put("kind", kind)
                                put("version", 4)
                                put("requestId", if (wrongBinding) "other" else frame.string("requestId"))
                                put("token", frame.string("token"))
                                fields()
                            }.toString() + "\n"
                        val accepted = reply("accepted") { put("userEntryId", "user") }
                        val settled =
                            reply("settled") {
                                put("acceptedIdentity", identity(selected))
                                put("settledIdentity", identity(selected.copy(leaf = BranchLeafId("assistant"))))
                                put("text", "reply")
                                put(
                                    "image",
                                    buildJsonObject {
                                        put("userEntryId", "user")
                                        put("assistantEntryId", "assistant")
                                    },
                                )
                            }
                        (accepted + if (loseReceipt) "" else settled).encodeToByteArray()
                    }

                    else -> {
                        error("unexpected operation")
                    }
                }
            cursor = 0
            return length
        }

        override fun close() {
            closed = true
        }
    }
}
