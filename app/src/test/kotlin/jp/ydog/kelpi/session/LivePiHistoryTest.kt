package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.history.LiveHistoryWindow
import jp.ydog.kelpi.pi.readPiHistory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class LivePiHistoryTest {
    private val session = LiveSession(TerminalTarget(TerminalId("t1")), PiProcess(42, "100"), PiSessionId("p1"), BranchLeafId("c"))
    private val epoch = "80000000-0000-4000-8000-000000000000"

    private fun records(
        vararg ids: String,
        older: Boolean = false,
        leaf: String = "c",
        sessionId: String = "p1",
    ): String {
        val entries = ids.joinToString(",") { """{"id":"$it","type":"message","message":{"role":"user","content":"日本語 $it"}}""" }
        val identity = """{"pid":42,"startTicks":"100","sessionId":"$sessionId","leafId":"$leaf"}"""
        return """{"kind":"history","epoch":"$epoch","identity":$identity,"terminal":"t1","entries":[$entries],""" +
            """"older":$older,"newer":false}""" + "\n"
    }

    @Test
    fun `fragmented pages preserve ordered entry IDs across older and newer reads`() =
        runBlocking {
            val latest =
                readPiHistory(session, null, HistoryDirection.Newer) { Reply(records("b", "c", older = true)) }
                    as LiveHistoryResult.Page
            val initial = LiveHistoryWindow(latest.epoch, latest.leaf, latest.entries, latest.older)
            val older = Reply(records("a", leaf = "d"))
            val past =
                readPiHistory(session, initial.cursor(HistoryDirection.Older), HistoryDirection.Older) { older }
                    as LiveHistoryResult.Page
            val newer = Reply(records("d", leaf = "d"))
            val advance =
                readPiHistory(session, initial.cursor(HistoryDirection.Newer), HistoryDirection.Newer) { newer }
                    as LiveHistoryResult.Page
            val merged = initial.merge(past, HistoryDirection.Older).merge(advance, HistoryDirection.Newer)
            assertEquals(listOf("a", "b", "c", "d"), merged.entries.map { it.id })
            assertEquals(
                "日本語 a",
                merged.entries
                    .first()
                    .parts
                    .single()
                    .text,
            )
            assertFalse(merged.older)
            assertTrue(older.closed)
            assertTrue(newer.closed)
            assertTrue(older.sent.toString(Charsets.UTF_8).contains("\"direction\":\"older\""))
            assertTrue(newer.sent.toString(Charsets.UTF_8).contains("\"anchor\":\"c\""))
        }

    @Test
    fun `legacy bridge and mismatched or interrupted replies do not render history`() =
        runBlocking {
            val old = Reply("""{"kind":"error","error":"invalid input"}""" + "\n")
            val replaced = Reply(records("b", sessionId = "other"))
            val cut = Reply(records("b").dropLast(2))
            assertEquals(LiveHistoryResult.Unsupported, readPiHistory(session, null, HistoryDirection.Newer) { old })
            assertEquals(LiveHistoryResult.Unavailable, readPiHistory(session, null, HistoryDirection.Newer) { replaced })
            assertEquals(LiveHistoryResult.Unavailable, readPiHistory(session, null, HistoryDirection.Newer) { cut })
            assertTrue(old.closed && replaced.closed && cut.closed)
        }

    private class Reply(
        record: String,
    ) : ByteStreamTransport {
        private val bytes = record.encodeToByteArray()
        private var position = 0
        var closed = false
        val sent = ByteArrayOutputStream()

        override suspend fun read(
            destination: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (position == bytes.size) return -1
            val count = minOf(2, length, bytes.size - position)
            bytes.copyInto(destination, offset, position, position + count)
            position += count
            return count
        }

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            sent.write(source, offset, length)
            return length
        }

        override fun close() {
            closed = true
        }
    }
}
