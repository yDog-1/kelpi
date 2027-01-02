package jp.ydog.kelpi.terminal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class TerminalComposerImageTest {
    @Test
    fun pickerResultReturningToClosedComposerDoesNotReadOrReachNewTarget() =
        runBlocking {
            val pasted = mutableListOf<String>()
            var reads = 0
            val host = TerminalComposerHost(this)
            val imageTarget = TerminalImageTarget { _, _, _ -> error("A stale picker cannot send") }
            val target =
                TerminalComposerTarget({ true }, imageTarget) { text ->
                    pasted += text
                    TerminalPasteResult.Sent
                }
            host.open(target)
            val old = checkNotNull(host.images.session)
            old.beginPick()
            host.close()
            host.open(target)
            val current = checkNotNull(host.images.session)
            current.beginPick()
            old.finishPick {
                reads++
                image()
            }
            yield()
            assertEquals(0, reads)
            current.finishPick(null)
            assertFalse(host.images.canSend)
            host.edit("new text draft")
            host.send()
            yield()
            assertEquals(listOf("new text draft"), pasted)
        }

    @Test
    fun imageReadFinishingAfterTargetChangeCannotAttach() =
        runBlocking {
            val readStarted = CompletableDeferred<Unit>()
            val finishRead = CompletableDeferred<Unit>()
            val host = TerminalComposerHost(this)
            val destination = TerminalImageTarget { _, _, _ -> error("Unexpected image send") }
            host.open(TerminalComposerTarget({ true }, destination) { error("Unexpected text paste") })
            val session = checkNotNull(host.images.session)
            check(session.beginPick())
            session.finishPick {
                readStarted.complete(Unit)
                finishRead.await()
                image()
            }
            readStarted.await()
            host.images.invalidate()
            finishRead.complete(Unit)
            yield()
            host.images.send()
            assertFalse(host.images.canSend)
            assertFalse(host.images.showCaption)
        }

    @Test
    fun disconnectBeforeAdmissionDoesNotDeliverEvenAfterReconnect() =
        runBlocking {
            var available = true
            val prepared = CompletableDeferred<Unit>()
            val finishPreparing = CompletableDeferred<Unit>()
            val delivered = mutableListOf<String>()
            val host = TerminalComposerHost(this)
            val destination =
                TerminalImageTarget { _, caption, admit ->
                    prepared.complete(Unit)
                    finishPreparing.await()
                    if (admit()) {
                        delivered += caption
                        TerminalImageResult.Sent
                    } else {
                        TerminalImageResult.NotSent
                    }
                }
            host.open(TerminalComposerTarget({ available }, destination) { error("Unexpected text paste") })
            attach(host)
            yield()
            host.images.editCaption("do not deliver")
            host.images.send()
            prepared.await()
            available = false
            host.images.invalidate()
            available = true
            finishPreparing.complete(Unit)
            yield()
            assertEquals(emptyList<String>(), delivered)
            assertFalse(host.images.canSend)
        }

    @Test
    fun unconfirmedImageCannotBeRepeatedOrPastedAsText() =
        runBlocking {
            val delivered = mutableListOf<Pair<String, String>>()
            val pasted = mutableListOf<String>()
            val host = TerminalComposerHost(this)
            val destination =
                TerminalImageTarget { image, caption, admit ->
                    check(admit())
                    delivered += image.pngBase64 to caption
                    TerminalImageResult.DeliveryUnknown
                }
            host.open(
                TerminalComposerTarget({ true }, destination) { text ->
                    pasted += text
                    TerminalPasteResult.Sent
                },
            )
            host.edit("original text draft")
            attach(host)
            yield()
            host.images.editCaption("caption 日本語")
            host.images.send()
            host.images.send()
            yield()
            host.images.send()
            host.send()
            yield()
            assertEquals(listOf(PNG to "caption 日本語"), delivered)
            assertFalse(host.images.canSend)
            assertEquals(emptyList<String>(), pasted)
            checkNotNull(host.images.session).backToText()
            host.images.send()
            host.send()
            yield()
            assertEquals(listOf("original text draft"), pasted)
            assertEquals(listOf(PNG to "caption 日本語"), delivered)
        }

    @Test
    fun installedOfferChecksCapabilityAndRetiresPickerWithoutChangingTextDraft() =
        runBlocking {
            val host = TerminalComposerHost(this)
            val current = MutableStateFlow(true)
            val discovered = CompletableDeferred<TerminalImageTarget?>()
            val pasted = mutableListOf<String>()
            val offer = TerminalImageOffer({ current.value }, current) { discovered.await() }
            host.open(
                TerminalComposerTarget({ true }, null, offer) {
                    pasted += it
                    TerminalPasteResult.Sent
                },
            )
            host.edit("existing draft")
            assertEquals("Checking whether this Pi accepts images…", host.imageCapabilityMessage)
            assertNull(host.images.session)
            discovered.complete(TerminalImageTarget { _, _, _ -> error("Unexpected image send") })
            yield()
            val session = checkNotNull(host.images.session)
            assertNull(host.imageCapabilityMessage)
            assertFalse(session.fixture)
            check(session.beginPick())
            current.value = false
            session.finishPick { error("Stale picker must never read the selected file") }
            current.value = true
            assertFalse(session.canPick)
            assertFalse(session.canSend)
            assertEquals("existing draft", host.draft)
            host.send()
            yield()
            assertEquals(listOf("existing draft"), pasted)
        }

    @Test
    fun unsupportedOfferReportsCompletedDecisionAndLeavesTextAvailable() =
        runBlocking {
            val host = TerminalComposerHost(this)
            val current = MutableStateFlow(true)
            val discovered = CompletableDeferred<TerminalImageTarget?>()
            val pasted = mutableListOf<String>()
            val offer = TerminalImageOffer({ current.value }, current) { discovered.await() }
            host.open(
                TerminalComposerTarget({ true }, null, offer) {
                    pasted += it
                    TerminalPasteResult.Sent
                },
            )
            host.edit("ordinary paste")
            assertEquals("Checking whether this Pi accepts images…", host.imageCapabilityMessage)
            discovered.complete(null)
            yield()
            assertEquals("Image input is unavailable for this Pi.", host.imageCapabilityMessage)
            assertNull(host.images.session)
            host.send()
            yield()
            assertEquals(listOf("ordinary paste"), pasted)
            assertNull(host.imageCapabilityMessage)
        }

    @Test
    fun installedPngValidationRejectsTrailingBytesCorruptionAndOversize() {
        val bytes = Base64.getDecoder().decode(PNG)
        assertNotNull(TerminalImage.read(bytes.inputStream(), fixture = false))
        assertNull(TerminalImage.read((bytes + byteArrayOf(0)).inputStream(), fixture = false))
        assertNull(TerminalImage.read(bytes.copyOf(MAX_PNG_BYTES + 1).inputStream(), fixture = false))
        bytes[bytes.lastIndex] = 0
        assertNull(TerminalImage.read(bytes.inputStream(), fixture = false))
    }

    @Test
    fun onlyExactFixturePngCanBecomeAnAttachment() {
        assertNotNull(image())
        val bytes = Base64.getDecoder().decode(PNG)
        assertNull(TerminalImage.read((bytes + byteArrayOf(0)).inputStream()))
        assertNull(TerminalImage.read(bytes.dropLast(1).toByteArray().inputStream()))
        bytes[bytes.lastIndex] = 0
        assertNull(TerminalImage.read(bytes.inputStream()))
    }

    private fun attach(host: TerminalComposerHost) {
        val session = checkNotNull(host.images.session)
        check(session.beginPick())
        session.finishPick(::image)
    }

    private fun image() = TerminalImage.read(Base64.getDecoder().decode(PNG).inputStream())

    private companion object {
        const val PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
    }
}
