package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.history.HistoryDirection
import jp.ydog.kelpi.history.LiveHistoryResult
import jp.ydog.kelpi.history.LiveHistoryWindow
import jp.ydog.kelpi.pi.PiAttachment
import jp.ydog.kelpi.pi.PiBridgeHost
import jp.ydog.kelpi.pi.PiCapabilityMetadata
import jp.ydog.kelpi.pi.PiCompatibility
import jp.ydog.kelpi.pi.PiHistoryEvidence
import jp.ydog.kelpi.pi.PiHistoryRead
import jp.ydog.kelpi.pi.PiOperation
import jp.ydog.kelpi.pi.PiSessionClient
import jp.ydog.kelpi.pi.discoverPiAttachment
import jp.ydog.kelpi.pi.piCompatibility
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class LivePiHistoryTest {
    private val session = LiveSession(TerminalTarget(TerminalId("t1")), PiProcess(42, "100"), PiSessionId("p1"), BranchLeafId("c"))
    private val epoch = "80000000-0000-4000-8000-000000000000"
    private val rejected = """{"kind":"error","error":"invalid input"}""" + "\n"
    private val identity =
        """{"kind":"identity","bridge":"kelpi-streamlocal-v1","version":4,"terminal":"t1","identity":""" +
            """{"pid":42,"startTicks":"100","sessionId":"p1","leafId":"c"}}""" + "\n"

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
            val older = Reply(records("a", leaf = "d"))
            val newer = Reply(records("d", leaf = "d"))
            val responses = listOf(Reply(records("b", "c", older = true)), older, newer).iterator()
            val host = PiBridgeHost { responses.next() }
            val latest = firstPage(host).result as LiveHistoryResult.Page
            val initial = LiveHistoryWindow(latest.epoch, latest.leaf, latest.entries, latest.older)
            val past =
                PiHistoryEvidence.read(host, session, initial.cursor(HistoryDirection.Older), HistoryDirection.Older).result
                    as LiveHistoryResult.Page
            val advance =
                PiHistoryEvidence.read(host, session, initial.cursor(HistoryDirection.Newer), HistoryDirection.Newer).result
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
    fun `v0_3_0 and v0_4_1 keep chat while history differs on the safe read`() =
        runBlocking {
            val oldHost = hostWith(identity, rejected, identity)
            val old = observedIdentity(oldHost)
            val unsupported = firstPage(oldHost, old)
            val newHost = hostWith(identity, records("b"))
            val updated = observedIdentity(newHost)
            val page = firstPage(newHost, updated)
            assertEquals(LiveHistoryResult.Unsupported, unsupported.result)
            assertTrue(page.result is LiveHistoryResult.Page)
            assertEquals(PiCompatibility.MissingOrIncompatible, historyCompatibility(old, unsupported))
            assertEquals(PiCompatibility.Supported, historyCompatibility(updated, page))
            for ((attachment, read) in listOf(old to unsupported, updated to page)) {
                assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.Prompt, attachment, read.evidence))
                assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.Status, attachment, read.evidence))
            }
        }

    @Test
    fun `the default UI history fallback does not prove lack of history`() =
        runBlocking {
            val host = hostWith(identity)
            val verified = observedIdentity(host)
            val client: SessionClient = PiSessionClient(verified, this) { error("UI fallback must not open the bridge") }
            val fallback = client.history(session)
            assertEquals(LiveHistoryResult.Unsupported, fallback)
            assertEquals(PiCompatibility.Unknown, historyCompatibility(verified, PiHistoryRead(fallback)))
        }

    @Test
    fun `verified history evidence cannot cross host or session identities`() =
        runBlocking {
            for (replies in listOf(listOf(records("b")), listOf(rejected, identity))) {
                val host = hostWith(identity, *replies.toTypedArray())
                val attachment = observedIdentity(host)
                val read = firstPage(host, attachment)
                assertTrue(read.evidence != null)
                assertEquals(PiCompatibility.Unknown, historyCompatibility(observedIdentity(hostWith(identity)), read))
                for (different in listOf(
                    session.copy(terminal = TerminalTarget(TerminalId("t2"))),
                    session.copy(process = PiProcess(42, "101")),
                    session.copy(session = PiSessionId("p2")),
                )) {
                    assertEquals(PiCompatibility.Unknown, historyCompatibility(attachment.copy(session = different), read))
                }
                val advanced = attachment.copy(session = session.copy(leaf = BranchLeafId("d")))
                assertEquals(historyCompatibility(attachment, read), historyCompatibility(advanced, read))
            }
        }

    @Test
    fun `unverified rejection and transient failures do not prove missing history`() =
        runBlocking {
            for (confirmation in listOf("", identity.replace("\"version\":4", "\"version\":5"), identity.replace("p1", "p2"))) {
                assertUnavailable(hostWith(rejected, confirmation))
            }
            assertUnavailable(hostWith(records("b", sessionId = "other")))
            assertUnavailable(hostWith(records("b").dropLast(2)))
            assertUnavailable(PiBridgeHost { error("connection closed") })
        }

    @Test
    fun `a history-capable legacy bridge only establishes activity support with a recognized payload`() =
        runBlocking {
            for ((fields, expected) in listOf(
                """"activity":"working"""" to PiCompatibility.Supported,
                """"activity":"unknown"""" to PiCompatibility.Supported,
                """"activity":"future-state"""" to PiCompatibility.Unknown,
                """"activity":{}""" to PiCompatibility.Unknown,
                "" to PiCompatibility.Unknown,
            )) {
                val host = hostWith(identityWith(fields), records("b"))
                val attachment = observedIdentity(host)
                val page = firstPage(host, attachment)
                assertEquals(PiCompatibility.Supported, historyCompatibility(attachment, page))
                assertEquals(expected, piCompatibility(PiOperation.Activity, attachment))
            }
        }

    @Test
    fun `an explicit activity mismatch does not affect chat or history`() =
        runBlocking {
            val fields = """"activity":"working","capabilities":{"activity":"pi-activity-v2"}"""
            val host = hostWith(identityWith(fields), records("b"))
            val attachment = observedIdentity(host)
            val page = firstPage(host, attachment)
            assertEquals(PiCompatibility.MissingOrIncompatible, piCompatibility(PiOperation.Activity, attachment))
            assertEquals(PiActivity.Unknown, attachment.activity)
            assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.Prompt, attachment))
            assertEquals(PiCompatibility.Supported, historyCompatibility(attachment, page))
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
                val host = hostWith(confirmation, rejected, confirmation)
                val attachment = observedIdentity(host)
                val read = firstPage(host, attachment)
                assertEquals(metadata, attachment.capabilities)
                assertEquals(LiveHistoryResult.Unavailable, read.result)
                assertNull(read.evidence)
                assertEquals(PiCompatibility.Unknown, historyCompatibility(attachment, read))
            }
        }

    @Test
    fun `an advertised history mismatch skips only reads for the matching session`() =
        runBlocking {
            val page = Reply(records("b"))
            val fields = """"capabilities":{"history-v1":"branch-page-v2"}"""
            val discovery = Reply(identityWith(fields))
            val responses = listOf(discovery, page).iterator()
            val host = PiBridgeHost { responses.next() }
            val incompatible = observedIdentity(host)
            val skipped = firstPage(host, incompatible)
            assertEquals(LiveHistoryResult.Unsupported, skipped.result)
            assertNull(skipped.evidence)
            assertFalse(page.closed)
            assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.Prompt, incompatible))
            val stale = incompatible.copy(session = session.copy(process = PiProcess(42, "101")))
            assertTrue(firstPage(host, stale).result is LiveHistoryResult.Page)
            assertTrue(page.closed)
        }

    private fun identityWith(fields: String): String = if (fields.isEmpty()) identity else identity.removeSuffix("}\n") + ",$fields}\n"

    private fun hostWith(vararg records: String): PiBridgeHost {
        val responses = records.iterator()
        return PiBridgeHost { Reply(responses.next()) }
    }

    private suspend fun observedIdentity(host: PiBridgeHost): PiAttachment =
        discoverPiAttachment(session.terminal, requireProductionIdentity = true, host = host) { host.openSocket(session.process.pid) }

    private suspend fun firstPage(
        host: PiBridgeHost,
        attachment: PiAttachment? = null,
    ): PiHistoryRead = PiHistoryEvidence.read(host, session, null, HistoryDirection.Newer, attachment)

    private fun historyCompatibility(
        attachment: PiAttachment,
        read: PiHistoryRead,
    ): PiCompatibility = piCompatibility(PiOperation.History, attachment, read.evidence)

    private suspend fun assertUnavailable(host: PiBridgeHost) {
        val read = firstPage(host)
        assertEquals(LiveHistoryResult.Unavailable, read.result)
        assertNull(read.evidence)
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
