package jp.ydog.kelpi.pi

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.kelpi.session.BranchLeafId
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PiSessionClientTest {
    private val session = LiveSession(TerminalTarget(TerminalId("term")), PiProcess(42, "100"), PiSessionId("pi"), BranchLeafId("leaf"))
    private val request = RequestId("r1")

    @Test
    fun discoveryRequiresOneCompleteIdentity() {
        val identity = """{"kind":"identity","identity":{"pid":42,"startTicks":"100","sessionId":"pi","leafId":"leaf"}}""" + "\n"
        val sent = mutableListOf<String>()
        assertEquals(
            session,
            runBlocking { discoverPiSession(session.terminal) { ScriptedTransport(sent, identity) } },
        )
        assertEquals(listOf("""{"op":"identity"}""" + "\n"), sent)
        for (invalid in listOf(identity + identity, identity.trimEnd(), identity.replace("42", "\"42\""))) {
            assertThrows(IllegalStateException::class.java) {
                runBlocking { discoverPiSession(session.terminal) { ScriptedTransport(sent, invalid) } }
            }
        }
    }

    @Test
    fun streamsAndSettlesWithoutClaimingCompleteness() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client =
                client(
                    sent,
                    listOf(
                        """{"kind":"accepted","requestId":"r1"}
{"kind":"delta","requestId":"r1","text":"hello "}
{"kind":"delta","requestId":"r1","text":"world"}
{"kind":"settled","requestId":"r1","text":"hello world"}
""",
                    ),
                )
            assertEquals(SendOutcome.Accepted, client.send(session, request, "prompt"))
            yield()
            val run = client.currentRun.value as ChatRun.Settled
            assertEquals("hello world", run.text.value)
            assertEquals(TextCompleteness.Unknown, run.completeness)
            assertTrue(sent.single().contains("\"leafId\":\"leaf\""))
            assertEquals(SendOutcome.Rejected("one run only"), client.send(session, RequestId("r2"), "again"))
        }

    @Test
    fun lostAckRecoversByStatusWithoutResubmitting() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client = client(sent, listOf("", status("answer")))
            assertEquals(SendOutcome.Unknown, client.send(session, request, "prompt"))
            client.reconnect()
            assertEquals("answer", (client.currentRun.value as ChatRun.Settled).text.value)
            assertEquals(2, sent.size)
            assertTrue(sent[0].contains("\"op\":\"prompt-v3\""))
            val token = tokenField.find(sent[0])!!.groupValues[1]
            assertEquals("""{"op":"status","version":3,"requestId":"r1","token":"$token"}""" + "\n", sent[1])
            client.reconnect()
            assertEquals(2, sent.size)
        }

    @Test
    fun rejectsStaleSessionWithoutSubmitting() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client = client(sent, emptyList())
            assertEquals(SendOutcome.Stale, client.send(session.copy(leaf = null), request, "prompt"))
            assertTrue(sent.isEmpty())
        }

    @Test
    fun unverifiableStatusDoesNotReplaceInterruptedRunOrResendPrompt() =
        runBlocking {
            val valid = status("answer")
            val invalid =
                mapOf(
                    "legacy status" to """{"kind":"status","requestId":"r1","phase":"settled","text":"answer"}""".plus("\n"),
                    "identity from another request" to
                        """{"kind":"identity","identity":$currentIdentity}""".plus("\n") + valid,
                    "wrong request" to valid.replace("r1", "r2"),
                    "wrong token" to valid.replace(TOKEN_PLACEHOLDER, "wrong-token"),
                    "duplicate token key" to """{"token":"wrong-token",""" + valid.drop(1),
                    "wrong original branch" to valid.replace("\"leaf\"", "\"another-branch\""),
                    "different process" to valid.replace(currentIdentity, currentIdentity.replace("42", "43")),
                    "reused PID" to valid.replace(currentIdentity, currentIdentity.replace("100", "101")),
                    "different session" to valid.replace(currentIdentity, currentIdentity.replace("\"pi\"", "\"other\"")),
                    "missing current leaf" to valid.replace(",\"leafId\":\"advanced\"", ""),
                    "original leaf still current" to valid.replace("\"advanced\"", "\"leaf\""),
                    "wrong version" to valid.replace("\"version\":3", "\"version\":2"),
                    "wrong version type" to valid.replace("\"version\":3", "\"version\":\"3\""),
                    "incomplete response" to valid.trimEnd(),
                    "multiple records" to valid + valid,
                )
            for ((fault, response) in invalid) {
                val sent = mutableListOf<String>()
                val client = client(sent, listOf("", response))
                assertEquals(SendOutcome.Unknown, client.send(session, request, "prompt"))
                val interrupted = client.currentRun.value
                client.reconnect()
                assertTrue(fault, interrupted is ChatRun.Interrupted)
                assertEquals(fault, interrupted, client.currentRun.value)
                assertTrue(client.send(session, request, "prompt") is SendOutcome.Rejected)
                assertEquals(2, sent.size)
                assertEquals(1, sent.count { it.contains("\"op\":\"prompt-v3\"") })
            }
        }

    @Test
    fun rejectsOversizedAndMismatchedEvents() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client =
                client(
                    sent,
                    listOf(
                        """{"kind":"accepted","requestId":"other"}
""",
                    ),
                )
            assertTrue(client.send(session, request, "x".repeat(65_536)) is SendOutcome.Rejected)
            assertEquals(SendOutcome.Unknown, client.send(session, request, "prompt"))
            assertTrue(client.currentRun.value is ChatRun.Interrupted)
        }

    @Test
    fun malformedMissingAndOversizedRecordsRemainUnknown() =
        runBlocking {
            for (response in listOf("not json\n", "{\"kind\":\"accepted\"}\n", "x".repeat(397_313) + "\n", "{\"kind\":\"accepted\"}")) {
                val sent = mutableListOf<String>()
                val client = client(sent, listOf(response))
                assertEquals(SendOutcome.Unknown, client.send(session, request, "prompt"))
                assertTrue(client.currentRun.value is ChatRun.Interrupted)
                assertEquals(1, sent.size)
            }
        }

    @Test
    fun streamDropPreservesPartialTextAndRecoversFullStatus() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client =
                client(
                    sent,
                    listOf(
                        """{"kind":"accepted","requestId":"r1"}
{"kind":"delta","requestId":"r1","text":"partial"}
""",
                        status("unrelated"),
                        status("partial complete"),
                    ),
                )
            assertEquals(SendOutcome.Accepted, client.send(session, request, "prompt"))
            yield()
            assertEquals("partial", (client.currentRun.value as ChatRun.Interrupted).text.value)
            client.reconnect()
            assertEquals("partial", (client.currentRun.value as ChatRun.Interrupted).text.value)
            client.reconnect()
            assertEquals("partial complete", (client.currentRun.value as ChatRun.Settled).text.value)
            assertEquals(1, sent.count { it.contains("\"op\":\"prompt-v3\"") })
        }

    @Test
    fun unsettledOrMissingStatusCannotSettleAnInterruptedRun() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client = client(sent, listOf("", status("", phase = "accepted"), ""))
            assertEquals(SendOutcome.Unknown, client.send(session, request, "prompt"))
            client.reconnect()
            assertTrue(client.currentRun.value is ChatRun.Interrupted)
            client.reconnect()
            assertTrue(client.currentRun.value is ChatRun.Interrupted)
            assertEquals(1, sent.count { it.contains("\"op\":\"prompt-v3\"") })
        }

    @Test
    fun staleBridgeRejectionClearsRunAndAllowsNewAttempt() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client =
                client(
                    sent,
                    listOf(
                        """{"kind":"error","error":"stale identity"}
""",
                        """{"kind":"accepted","requestId":"r1"}
{"kind":"settled","requestId":"r1","text":"ok"}
""",
                    ),
                )
            assertEquals(SendOutcome.Stale, client.send(session, request, "prompt"))
            assertEquals(null, client.currentRun.value)
            assertEquals(SendOutcome.Accepted, client.send(session, request, "prompt"))
        }

    @Test
    fun postSettlementRecordsCannotPublishSettled() =
        runBlocking {
            val client =
                client(
                    mutableListOf(),
                    listOf(
                        """{"kind":"accepted","requestId":"r1"}
{"kind":"settled","requestId":"r1","text":"ok"}
{"kind":"delta","requestId":"r1","text":"late"}
""",
                    ),
                )
            assertEquals(SendOutcome.Accepted, client.send(session, request, "prompt"))
            yield()
            assertTrue(client.currentRun.value is ChatRun.Interrupted)
        }

    @Test
    fun reconnectDoesNotCancelDelayedInitialOpen() =
        runBlocking {
            val sent = mutableListOf<String>()
            val opening = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var opens = 0
            val client =
                PiSessionClient(session, this) {
                    opens++
                    opening.complete(Unit)
                    release.await()
                    ScriptedTransport(sent, """{"kind":"accepted","requestId":"r1"}""" + "\n")
                }
            val send = async { client.send(session, request, "prompt") }
            opening.await()
            assertEquals(null, client.currentRun.value)
            assertEquals(SendOutcome.Rejected("one run only"), client.send(session, RequestId("r2"), "other"))
            client.reconnect()
            assertEquals(1, opens)
            assertTrue(sent.isEmpty())
            release.complete(Unit)
            assertEquals(SendOutcome.Accepted, send.await())
            assertTrue(sent.single().contains("\"op\":\"prompt-v3\""))
        }

    @Test
    fun reconnectLeavesReceivingStreamOpenUntilItActuallyStops() =
        runBlocking {
            val sent = mutableListOf<String>()
            val reading = CompletableDeferred<Unit>()
            val disconnect = CompletableDeferred<Unit>()
            var closed = false
            var opens = 0
            val client =
                PiSessionClient(session, this) {
                    if (++opens == 1) {
                        val delegate = ScriptedTransport(sent, """{"kind":"accepted","requestId":"r1"}""" + "\n")
                        object : ByteStreamTransport by delegate {
                            override suspend fun read(
                                destination: ByteArray,
                                offset: Int,
                                length: Int,
                            ): Int {
                                val count = delegate.read(destination, offset, length)
                                if (count == -1) {
                                    reading.complete(Unit)
                                    disconnect.await()
                                }
                                return count
                            }

                            override fun close() {
                                closed = true
                            }
                        }
                    } else {
                        ScriptedTransport(sent, status("recovered"))
                    }
                }
            assertEquals(SendOutcome.Accepted, client.send(session, request, "prompt"))
            reading.await()
            client.reconnect()
            assertEquals(1, opens)
            assertTrue(client.currentRun.value is ChatRun.Receiving)
            assertTrue(!closed)
            disconnect.complete(Unit)
            yield()
            assertTrue(client.currentRun.value is ChatRun.Interrupted)
            client.reconnect()
            assertTrue(closed)
            assertEquals("recovered", (client.currentRun.value as ChatRun.Settled).text.value)
            assertEquals(1, sent.count { it.contains("\"op\":\"prompt-v3\"") })
        }

    @Test
    fun changedHostKeyBeforeWriteIsRejectedAndAllowsRetry() =
        runBlocking {
            var first = true
            val client =
                PiSessionClient(session, this) {
                    if (first) {
                        first = false
                        throw SshTransportException.HostKeyRejected(
                            "host",
                            22,
                            "fingerprint",
                            SshTransportException.HostKeyRejected.Reason.CHANGED,
                            null,
                        )
                    }
                    ScriptedTransport(
                        mutableListOf(),
                        """{"kind":"error","error":"stale identity"}
""",
                    )
                }
            assertTrue(client.send(session, request, "prompt") is SendOutcome.Rejected)
            assertEquals(null, client.currentRun.value)
            assertEquals(SendOutcome.Stale, client.send(session, request, "again"))
        }

    @Test
    fun cancelledCallerDoesNotPreventDefinitiveRejectionCleanup() =
        runBlocking {
            val reading = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            var first = true
            val client =
                PiSessionClient(session, this) {
                    if (first) {
                        first = false
                        val delegate =
                            ScriptedTransport(
                                mutableListOf(),
                                """{"kind":"error","error":"stale identity"}
""",
                            )
                        object : ByteStreamTransport by delegate {
                            override suspend fun read(
                                destination: ByteArray,
                                offset: Int,
                                length: Int,
                            ): Int {
                                reading.complete(Unit)
                                release.await()
                                return delegate.read(destination, offset, length)
                            }

                            override fun close() {
                                closed.complete(Unit)
                            }
                        }
                    } else {
                        ScriptedTransport(
                            mutableListOf(),
                            """{"kind":"error","error":"stale identity"}
""",
                        )
                    }
                }
            val send = async { client.send(session, request, "prompt") }
            reading.await()
            send.cancel()
            release.complete(Unit)
            closed.await()
            assertEquals(SendOutcome.Stale, client.send(session, request, "retry"))
        }

    private val currentIdentity = """{"pid":42,"startTicks":"100","sessionId":"pi","leafId":"advanced"}"""

    private fun status(
        text: String,
        phase: String = "settled",
    ): String {
        val original = """{"pid":42,"startTicks":"100","sessionId":"pi","leafId":"leaf"}"""
        return """{"kind":"status","version":3,"requestId":"r1","token":"$TOKEN_PLACEHOLDER","phase":"$phase","text":"$text",""" +
            """"acceptedIdentity":$original,"currentIdentity":$currentIdentity}""" + "\n"
    }

    private fun kotlinx.coroutines.CoroutineScope.client(
        sent: MutableList<String>,
        replies: List<String>,
    ): PiSessionClient {
        val queue = ArrayDeque(replies)
        return PiSessionClient(session, this) { ScriptedTransport(sent, queue.removeFirst()) }
    }
}

private const val TOKEN_PLACEHOLDER = "test-token-placeholder"
private val tokenField = Regex("\"token\":\"([^\"]+)\"")
private val streamKind = Regex("\"kind\":\"(accepted|delta|settled)\",")

private class ScriptedTransport(
    private val sent: MutableList<String>,
    response: String,
) : ByteStreamTransport {
    private val bytes by lazy {
        val token =
            tokenField
                .find(sent.last())
                ?.groupValues
                ?.get(1)
                .orEmpty()
        streamKind
            .replace(response) { "${it.value}\"version\":3,\"token\":\"$token\"," }
            .replace(TOKEN_PLACEHOLDER, token)
            .toByteArray()
    }
    private var index = 0

    override suspend fun read(
        destination: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (index == bytes.size) return -1
        val count = minOf(length, bytes.size - index, 7)
        bytes.copyInto(destination, offset, index, index + count)
        index += count
        return count
    }

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        sent.add(source.copyOfRange(offset, offset + length).toString(Charsets.UTF_8))
        return length
    }

    override fun close() = Unit
}
