package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.history.LiveHistoryWindow
import jp.ydog.kelpi.pi.PiAttachment
import jp.ydog.kelpi.pi.PiCapabilityMetadata
import jp.ydog.kelpi.pi.PiCompatibility
import jp.ydog.kelpi.pi.PiOperation
import jp.ydog.kelpi.pi.discoverPiAttachment
import jp.ydog.kelpi.pi.piCompatibility
import jp.ydog.kelpi.pi.readPiHistory
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
        val identity = """{"pid":42,"startTicks":"100","sessionId":"$sessionId","leafId":"$leaf","future":true}"""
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

    private val legacyAttachment = PiAttachment(session, permit = null, production = true)
    private val rejected = """{"kind":"error","error":"invalid input"}""" + "\n"
    private val identity =
        """{"kind":"identity","bridge":"kelpi-streamlocal-v1","version":4,"terminal":"t1","identity":""" +
            """{"pid":42,"startTicks":"100","sessionId":"p1","leafId":"c"}}""" + "\n"

    @Test
    fun `v0_3_0 and v0_4_1 keep chat while history differs on the safe read`() =
        runBlocking {
            val legacy = listOf(Reply(rejected), Reply(identity)).iterator()
            val unsupported = readPiHistory(session, null, HistoryDirection.Newer) { legacy.next() }
            val page = readPiHistory(session, null, HistoryDirection.Newer) { Reply(records("b")) }
            assertEquals(LiveHistoryResult.Unsupported, unsupported)
            assertTrue(page is LiveHistoryResult.Page)
            assertEquals(PiCompatibility.MissingOrIncompatible, piCompatibility(PiOperation.History, legacyAttachment, unsupported))
            assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.History, legacyAttachment, page))
            for (evidence in listOf(unsupported, page)) {
                assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.Prompt, legacyAttachment, evidence))
                assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.Status, legacyAttachment, evidence))
            }
        }

    @Test
    fun `unverified rejection and transient failures do not prove missing history`() =
        runBlocking {
            for (confirmation in listOf("", identity.replace("\"version\":4", "\"version\":5"), identity.replace("p1", "p2"))) {
                val responses = listOf(Reply(rejected), Reply(confirmation)).iterator()
                assertUnknownHistory { responses.next() }
            }
            assertUnknownHistory { Reply(records("b", sessionId = "other")) }
            assertUnknownHistory { Reply(records("b").dropLast(2)) }
            assertUnknownHistory { error("connection closed") }
        }

    @Test
    fun `a history-capable legacy bridge only establishes activity support with a recognized payload`() =
        runBlocking {
            val page = readPiHistory(session, null, HistoryDirection.Newer) { Reply(records("b")) }
            for ((fields, expected) in listOf(
                """"activity":"working"""" to PiCompatibility.Supported,
                """"activity":"unknown"""" to PiCompatibility.Supported,
                """"activity":"future-state"""" to PiCompatibility.Unknown,
                """"activity":{}""" to PiCompatibility.Unknown,
                "" to PiCompatibility.Unknown,
            )) {
                val attachment = observedIdentity(fields)
                assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.History, attachment, page))
                assertEquals(expected, piCompatibility(PiOperation.Activity, attachment))
            }
        }

    @Test
    fun `an explicit activity mismatch does not affect chat or history`() =
        runBlocking {
            val attachment = observedIdentity(""""activity":"working","capabilities":{"activity":"pi-activity-v2"}""")
            val page = readPiHistory(session, null, HistoryDirection.Newer, attachment) { Reply(records("b")) }
            assertEquals(PiCompatibility.MissingOrIncompatible, piCompatibility(PiOperation.Activity, attachment))
            assertEquals(PiActivity.Unknown, attachment.activity)
            assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.Prompt, attachment))
            assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.History, attachment, page))
        }

    @Test
    fun `a generic history rejection is inconclusive with malformed or partial advertisements`() =
        runBlocking {
            for ((fields, metadata) in listOf(
                """"capabilities":[]""" to PiCapabilityMetadata.Malformed,
                """"capabilities":{"activity":"pi-activity-v1"}""" to
                    PiCapabilityMetadata.Present(buildJsonObject { put("activity", "pi-activity-v1") }),
            )) {
                val confirmation = identityWith(fields)
                val responses = listOf(Reply(rejected), Reply(confirmation)).iterator()
                assertUnknownHistory { responses.next() }
                val attachment = observedIdentity(fields)
                assertEquals(metadata, attachment.capabilities)
                assertEquals(PiCompatibility.Unknown, piCompatibility(PiOperation.History, attachment, LiveHistoryResult.Unsupported))
            }
        }

    @Test
    fun `an advertised history mismatch skips only reads for the matching session`() =
        runBlocking {
            val incompatible = observedIdentity(""""capabilities":{"history-v1":"branch-page-v2"}""")
            val reads = mutableListOf<Reply>()
            val open = { Reply(records("b")).also(reads::add) }
            assertEquals(LiveHistoryResult.Unsupported, readPiHistory(session, null, HistoryDirection.Newer, incompatible) { open() })
            assertTrue(reads.isEmpty())
            assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.Prompt, incompatible))
            val stale = incompatible.copy(session = session.copy(process = PiProcess(42, "101")))
            assertTrue(readPiHistory(session, null, HistoryDirection.Newer, stale) { open() } is LiveHistoryResult.Page)
            assertTrue(reads.single().closed)
        }

    private fun identityWith(fields: String): String = if (fields.isEmpty()) identity else identity.removeSuffix("}\n") + ",$fields}\n"

    private suspend fun observedIdentity(fields: String): PiAttachment =
        discoverPiAttachment(session.terminal, requireProductionIdentity = true) { Reply(identityWith(fields)) }

    private suspend fun assertUnknownHistory(open: suspend () -> ByteStreamTransport) {
        val result = readPiHistory(session, null, HistoryDirection.Newer, open = open)
        assertEquals(LiveHistoryResult.Unavailable, result)
        assertEquals(PiCompatibility.Unknown, piCompatibility(PiOperation.History, legacyAttachment, result))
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
