package jp.ydog.kelpi.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TerminalAttachmentTest {
    private val target = TerminalTarget(TerminalId("existing"))

    @Test
    fun remoteEventsStayOrderedAndInputKindsStayDistinct() =
        runBlocking {
            val stream = FakeStream()
            val engine = RecordingEngine()
            val attachment = TerminalAttachmentOwner(engine) { _, _, _ -> stream }.attach(target, 80u, 24u)
            stream.events.send(TerminalEvent.Data("before".encodeToByteArray()))
            stream.events.send(TerminalEvent.Resize(80u, 24u))
            stream.events.send(TerminalEvent.Data("after".encodeToByteArray()))
            stream.events.send(TerminalEvent.Closed)
            assertTrue(attachment.write("key".encodeToByteArray()))
            attachment.automaticInput("reply".encodeToByteArray())
            attachment.viewportResize(100u, 30u)
            attachment.receive()
            assertFalse(attachment.write("late".encodeToByteArray()))
            attachment.close()
            assertEquals(listOf("data:before", "resize:80:24", "data:after"), engine.events)
            assertEquals(listOf("human:key", "automatic:reply", "resize:100:30"), stream.sent)
        }

    @Test
    fun oldCallbacksCannotWriteToANewAttachment() =
        runBlocking {
            val oldStream = FakeStream()
            val old = TerminalAttachmentOwner(RecordingEngine()) { _, _, _ -> oldStream }.attach(target, 80u, 24u)
            val reader = launch { old.receive() }
            yield()
            old.close()
            reader.join()
            val newStream = FakeStream()
            val fresh = TerminalAttachmentOwner(RecordingEngine()) { _, _, _ -> newStream }.attach(target, 80u, 24u)
            old.write("stale".encodeToByteArray())
            old.automaticInput("stale".encodeToByteArray())
            old.viewportResize(1u, 1u)
            old.close()
            fresh.write("live".encodeToByteArray())
            assertEquals(listOf("close"), oldStream.sent)
            assertEquals(listOf("human:live"), newStream.sent)
        }

    @Test
    fun concurrentReplacementInvalidatesPreviousGeneration() =
        runBlocking {
            val firstStream = FakeStream()
            val secondStream = FakeStream()
            val opening = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val target = TerminalTarget(TerminalId("existing"))
            val owner =
                TerminalAttachmentOwner(RecordingEngine()) { requested, _, _ ->
                    assertEquals(target, requested)
                    if (!opening.isCompleted) {
                        opening.complete(Unit)
                        release.await()
                        firstStream
                    } else {
                        secondStream
                    }
                }
            val first = async { owner.attach(target, 80u, 24u) }
            opening.await()
            val second = async { owner.attach(target, 80u, 24u) }
            release.complete(Unit)
            val old = first.await()
            val fresh = second.await()
            old.write("stale".encodeToByteArray())
            old.automaticInput("stale".encodeToByteArray())
            old.viewportResize(1u, 1u)
            fresh.write("live".encodeToByteArray())
            assertEquals(listOf("close"), firstStream.sent)
            assertEquals(listOf("human:live"), secondStream.sent)
            owner.close()
            owner.close()
            assertEquals(listOf("human:live", "close"), secondStream.sent)
        }

    @Test
    fun receiveFailureClosesAndInvalidatesCallbacks() =
        runBlocking {
            val stream = FakeStream()
            val attachment = TerminalAttachmentOwner(RecordingEngine()) { _, _, _ -> stream }.attach(target, 80u, 24u)
            val failure = IllegalStateException("receive failed")
            stream.events.close(failure)
            try {
                attachment.receive()
                fail("receive should fail")
            } catch (actual: IllegalStateException) {
                assertEquals("receive failed", actual.message)
            }
            attachment.write("late".encodeToByteArray())
            attachment.automaticInput("late".encodeToByteArray())
            attachment.viewportResize(1u, 1u)
            attachment.close()
            assertEquals(listOf("close"), stream.sent)
        }

    @Test
    fun cancelledReaderFinishesCloseBeforeReturning() =
        runBlocking {
            val stream = FakeStream()
            val closeStarted = CompletableDeferred<Unit>()
            val allowClose = CompletableDeferred<Unit>()
            stream.onClose = {
                closeStarted.complete(Unit)
                allowClose.await()
            }
            val attachment = TerminalAttachmentOwner(RecordingEngine()) { _, _, _ -> stream }.attach(target, 80u, 24u)
            val reader = launch { attachment.receive() }
            yield()
            reader.cancel()
            closeStarted.await()
            val lateWrite = launch { attachment.write("late".encodeToByteArray()) }
            allowClose.complete(Unit)
            reader.cancelAndJoin()
            lateWrite.join()
            attachment.close()
            assertEquals(listOf("close"), stream.sent)
        }

    @Test
    fun cancelledCloseStillFinishesDetachOnce() =
        runBlocking {
            val stream = FakeStream()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            stream.onClose = {
                started.complete(Unit)
                release.await()
            }
            val attachment = TerminalAttachmentOwner(RecordingEngine()) { _, _, _ -> stream }.attach(target, 80u, 24u)
            val closer = launch { attachment.close() }
            started.await()
            closer.cancel()
            release.complete(Unit)
            closer.join()
            attachment.close()
            attachment.write("late".encodeToByteArray())
            assertEquals(listOf("close"), stream.sent)
        }

    private class RecordingEngine : TerminalEngine {
        val events = mutableListOf<String>()

        override fun output(bytes: ByteArray) {
            events += "data:${bytes.decodeToString()}"
        }

        override fun remoteResize(
            cols: UShort,
            rows: UShort,
        ) {
            events += "resize:$cols:$rows"
        }
    }

    private class FakeStream : TerminalStream {
        val events = Channel<TerminalEvent>(Channel.UNLIMITED)
        val sent = mutableListOf<String>()
        var onClose: suspend () -> Unit = {}

        override suspend fun receive(): TerminalEvent = events.receive()

        override suspend fun write(bytes: ByteArray) {
            sent += "human:${bytes.decodeToString()}"
        }

        override suspend fun writeAutomaticInput(bytes: ByteArray) {
            sent += "automatic:${bytes.decodeToString()}"
        }

        override suspend fun resize(
            cols: UShort,
            rows: UShort,
        ) {
            sent += "resize:$cols:$rows"
        }

        override suspend fun close() {
            sent += "close"
            onClose()
            events.trySend(TerminalEvent.Closed)
        }
    }
}
