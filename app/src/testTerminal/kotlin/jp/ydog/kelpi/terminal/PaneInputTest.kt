package jp.ydog.kelpi.terminal

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class PaneInputTest {
    @Test
    fun discardedGenerationDropsPendingAndLateCallbacksWithoutFeedingReplacement() =
        runBlocking {
            val detached = PaneInputQueue()
            val replacement = PaneInputQueue()
            val lateReply = { detached.offer(PaneInput.Reply(byteArrayOf(42))) }
            detached.offer(PaneInput.Keyboard(byteArrayOf(1)))
            detached.discard()
            lateReply()
            replacement.offer(PaneInput.Keyboard(byteArrayOf(7)))

            val sent = mutableListOf<PaneInput>()
            val oldWriter = launch { detached.drain { sent += it } }
            val newWriter = launch { replacement.drain { sent += it } }
            yield()
            replacement.discard()
            oldWriter.join()
            newWriter.join()
            assertEquals(listOf(7.toByte()), sent.map { (it as PaneInput.Keyboard).bytes.single() })
        }
}
