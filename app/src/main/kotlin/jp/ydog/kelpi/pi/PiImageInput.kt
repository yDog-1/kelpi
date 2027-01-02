package jp.ydog.kelpi.pi

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatText
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.terminal.TerminalImage
import jp.ydog.kelpi.terminal.TerminalImageResult
import jp.ydog.kelpi.terminal.validImageCaption
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

internal fun PiAttachment.supportsImage(session: LiveSession): Boolean =
    this.session == session && permit != null && piCompatibility(PiOperation.Image, this) == PiCompatibility.Supported

/** Never move the confirmation or payload to a different channel, even after a lost receipt. */
internal suspend fun submitPiImage(
    attachment: PiAttachment,
    image: TerminalImage,
    caption: String,
    open: suspend () -> ByteStreamTransport?,
    admit: suspend () -> Boolean,
): TerminalImageResult {
    val session = attachment.session
    if (!attachment.supportsImage(session) || !validImageCaption(caption)) return TerminalImageResult.NotSent
    val expected = identity(session)
    val request = RequestId(UUID.randomUUID().toString())
    val binding = Submission(request)
    var claimed = false
    val result =
        try {
            val transport = open() ?: return TerminalImageResult.NotSent
            try {
                val wire = PiBridgeWire(transport)
                val submitted =
                    withTimeoutOrNull(15_000) {
                        val prepare =
                            buildJsonObject {
                                put("op", "image-prepare-v1")
                                put("version", PROTOCOL_VERSION)
                                put("terminal", session.terminal.id.value)
                                put("expected", expected)
                                put("attachPermit", checkNotNull(attachment.permit))
                            }.toString().plus("\n").encodeToByteArray()
                        wire.write(prepare)
                        val reply = checkNotNull(wire.read())
                        check(reply["kind"] == JsonPrimitive("image-prepared") && reply["version"] == JsonPrimitive(PROTOCOL_VERSION))
                        val confirmation = reply.string("confirmation")
                        check(UUID.fromString(confirmation).toString() == confirmation)
                        val payload =
                            binding.encode(PiOperation.Image.wireName) {
                                put("confirmation", confirmation)
                                put("png", image.pngBase64)
                                if (caption.isNotEmpty()) put("caption", caption)
                            }
                        if (payload.size > MAX_INPUT || !admit()) return@withTimeoutOrNull false
                        claimed = true
                        wire.write(payload)
                        true
                    }
                if (submitted != true) null else withTimeoutOrNull(30_000) { wire.imageReceipt(binding, session, request, expected) }
            } finally {
                transport.close()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: HostTrustFailure) {
            throw failure
        } catch (_: Exception) {
            null
        }
    return result ?: if (claimed) TerminalImageResult.DeliveryUnknown else TerminalImageResult.NotSent
}

private suspend fun PiBridgeWire.imageReceipt(
    binding: Submission,
    session: LiveSession,
    request: RequestId,
    expected: JsonObject,
): TerminalImageResult {
    val accepted = checkNotNull(read())
    if (accepted["kind"] == JsonPrimitive("error") &&
        accepted.string("error") in setOf("invalid image input", "stale image selection", "busy, stale or duplicate")
    ) {
        return TerminalImageResult.NotSent
    }
    check(accepted["kind"] == JsonPrimitive("accepted"))
    binding.requireMatch(accepted)
    val user = accepted.string("userEntryId")
    check(user.isNotEmpty() && JsonPrimitive(user) != expected["leafId"])
    val streamed = StringBuilder()
    while (true) {
        val reply = checkNotNull(read())
        binding.requireMatch(reply)
        when (reply.string("kind")) {
            "delta" -> {
                val delta = reply.string("text")
                check(delta.length <= MAX_TEXT - streamed.length)
                streamed.append(delta)
            }

            "settled" -> {
                val settlement = reply.verifiedSettlement(ChatRun.Receiving(session, request, ChatText(streamed.toString())))
                val image = reply["image"] as? JsonObject ?: error("missing image receipt")
                val assistant = image.string("assistantEntryId")
                check(image.string("userEntryId") == user && settlement.leaf.value != user)
                check(assistant.isNotEmpty() && assistant != user && JsonPrimitive(assistant) != expected["leafId"])
                return TerminalImageResult.Sent
            }

            else -> {
                error("unexpected image reply")
            }
        }
    }
}
