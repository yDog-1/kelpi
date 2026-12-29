package jp.ydog.kelpi.pi

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.kelpi.chat.ChatController
import jp.ydog.kelpi.chat.ChatRecovery
import jp.ydog.kelpi.chat.Phase
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.BranchLeafId
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.ChatText
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.PiTurnCheckpoint
import jp.ydog.kelpi.session.PiTurnCheckpoints
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import jp.ydog.kelpi.session.TextCompleteness
import jp.ydog.kelpi.transport.HostTrustFailure
import jp.ydog.kelpi.transport.HostTrustState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PiSessionClientTest {
    private val session = LiveSession(TerminalTarget(TerminalId("term")), PiProcess(42, "100"), PiSessionId("pi"), BranchLeafId("leaf"))
    private val request = RequestId("r1")

    @Test
    fun discoveryRequiresOneCompleteIdentity() {
        val identity = """{"kind":"identity","identity":{"pid":42,"startTicks":"100","sessionId":"pi","leafId":"leaf"}}""" + "\n"
        val sent = mutableListOf<String>()
        assertEquals(
            session,
            runBlocking { discoverPiAttachment(session.terminal) { ScriptedTransport(sent, identity) }.session },
        )
        assertEquals(listOf("""{"op":"identity"}""" + "\n"), sent)
        for (invalid in listOf(identity + identity, identity.trimEnd(), identity.replace("42", "\"42\""))) {
            assertThrows(IllegalStateException::class.java) {
                runBlocking { discoverPiAttachment(session.terminal) { ScriptedTransport(sent, invalid) } }
            }
        }
    }

    @Test
    fun productionDiscoveryRejectsLegacyAndMismatchedTerminalIdentity() {
        val fields = """"identity":{"pid":42,"startTicks":"100","sessionId":"pi","leafId":"leaf"}"""
        val production = """"bridge":"kelpi-streamlocal-v1","version":4"""
        val sent = mutableListOf<String>()

        fun discover(response: String) =
            runBlocking {
                discoverPiAttachment(
                    session.terminal,
                    requireProductionIdentity = true,
                ) { ScriptedTransport(sent, response + "\n") }.session
            }
        assertEquals(session, discover("""{"kind":"identity",$production,"terminal":"term",$fields}"""))
        assertThrows(IllegalStateException::class.java) { discover("""{"kind":"identity",$fields}""") }
        assertThrows(IllegalStateException::class.java) { discover("""{"kind":"identity",$production,$fields}""") }
        assertThrows(IllegalStateException::class.java) { discover("""{"kind":"identity",$production,"terminal":"t2",$fields}""") }
    }

    @Test
    fun productionIdentityWithCapabilitiesKeepsTheExistingIdentityExchange() =
        runBlocking {
            val response =
                """{"kind":"identity","bridge":"kelpi-streamlocal-v1","version":4,"terminal":"term",""" +
                    """"identity":{"pid":42,"startTicks":"100","sessionId":"pi","leafId":"leaf","extra":0},""" +
                    """"capabilities":{"activity":"pi-activity-v1","history-v1":"branch-page-v1","future-action":{"schema":"new"}},"extra":true}"""
            val sent = mutableListOf<String>()
            val attachment =
                discoverPiAttachment(session.terminal, requireProductionIdentity = true) {
                    ScriptedTransport(sent, "$response\n")
                }
            assertEquals(listOf("""{"op":"identity","version":4}""" + "\n"), sent)
            assertEquals(session, attachment.session)
            assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.Prompt, attachment))
            assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.History, attachment))
            assertEquals(PiCompatibility.Supported, piCompatibility(PiOperation.Activity, attachment))
        }

    @Test
    fun capabilityDecisionsUseOperationSchemasNotVersionNumbers() {
        val verified = PiAttachment(session, permit = null, production = true)

        fun history(fields: String) =
            piCompatibility(
                PiOperation.History,
                verified.copy(capabilities = Json.parseToJsonElement(fields).jsonObject.piCapabilities()),
            )
        assertEquals(PiCompatibility.Supported, history("""{"version":4,"capabilities":{"history-v1":"branch-page-v1"}}"""))
        assertEquals(PiCompatibility.Supported, history("""{"version":9,"capabilities":{"history-v1":"branch-page-v1"}}"""))
        assertEquals(PiCompatibility.MissingOrIncompatible, history("""{"version":4,"capabilities":{"history-v1":"branch-page-v2"}}"""))
        assertEquals(PiCompatibility.MissingOrIncompatible, history("""{"capabilities":{"history-v1":false}}"""))
        assertEquals(PiCompatibility.Unknown, history("""{"capabilities":{"future-op":"v1"}}"""))
        assertEquals(PiCompatibility.Unknown, history("""{"capabilities":{"history-v1":{"future-field":1}}}"""))
        assertEquals(PiCompatibility.Unknown, piCompatibility(PiOperation.Prompt, null))
        assertEquals(PiCompatibility.Unknown, piCompatibility(PiOperation.Prompt, verified.copy(production = false)))
    }

    @Test
    fun losingForegroundRejectsThePromptWithoutCreatingAnUncertainRun() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client =
                PiSessionClient(PiAttachment(session, null, production = true), this, requireForeground = true) {
                    if (sent.isEmpty()) {
                        ScriptedTransport(sent, """{"kind":"error","error":"not foreground"}""" + "\n")
                    } else {
                        throw IllegalStateException("foreground lost")
                    }
                }
            assertEquals(SendOutcome.Stale, client.send(session, request, "prompt"))
            assertTrue(sent.single().contains("\"requireForeground\":true"))
            assertEquals(null, client.runs.value[session.key])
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
            val run = client.runs.value[session.key] as ChatRun.Settled
            assertEquals("hello world", run.text.value)
            assertEquals(TextCompleteness.Unknown, run.completeness)
            assertTrue(sent.single().contains("\"leafId\":\"leaf\""))
            assertEquals(SendOutcome.Stale, client.send(session, RequestId("r2"), "again"))
        }

    @Test
    fun sequentialSendsUseSettledIdentityAndPriorToken() =
        runBlocking {
            for (recover in listOf(false, true)) {
                val sent = mutableListOf<String>()
                val first = """{"kind":"accepted","requestId":"r1"}
{"kind":"settled","requestId":"r1","text":"first"}
"""
                val second = """{"kind":"accepted","requestId":"r2"}
{"kind":"settled","requestId":"r2","text":"second"}
"""
                val client = client(sent, if (recover) listOf("", status("first"), second) else listOf(first, second))
                assertEquals(if (recover) SendOutcome.Unknown else SendOutcome.Accepted, client.send(session, request, "first"))
                if (recover) client.reconnect(session) else yield()
                assertEquals("first", (client.runs.value[session.key] as ChatRun.Settled).text.value)
                val advanced = session.copy(leaf = BranchLeafId("advanced"))
                assertEquals(SendOutcome.Stale, client.send(session, RequestId("stale"), "stale"))
                assertEquals(SendOutcome.Accepted, client.send(advanced, RequestId("r2"), "second"))
                yield()
                assertEquals("second", (client.runs.value[session.key] as ChatRun.Settled).text.value)
                val prompts = sent.filter { it.contains("\"op\":\"prompt-v4\"") }
                assertEquals(2, prompts.size)
                val firstToken = tokenField.find(prompts[0])!!.groupValues[1]
                assertTrue(prompts[0].contains("\"priorToken\":null"))
                assertTrue(prompts[1].contains("\"priorToken\":\"$firstToken\""))
                assertTrue(prompts[1].contains("\"leafId\":\"advanced\""))
                assertTrue(tokenField.find(prompts[1])!!.groupValues[1] != firstToken)
            }
        }

    @Test
    fun promptChannelTrustFailureAfterPreparationPreservesTheSettledReplyOnReattach() =
        runBlocking {
            val lifetime = Job(coroutineContext[Job])
            val live = Job(lifetime)
            val scope = CoroutineScope(coroutineContext + live)
            val recovery = ChatRecovery()
            val drafts = DraftController(InMemoryDraftPersistence(), CoroutineScope(coroutineContext + lifetime), Dispatchers.Unconfined)
            val trust = MutableStateFlow(HostTrustState.Snapshot())
            val sent = mutableListOf<String>()
            val advanced = session.copy(leaf = BranchLeafId("advanced"))
            val reason = HostTrustFailure.Reason.CHANGED
            var rejectedOpen = false
            val client =
                PiSessionClient(session, scope, turns = recovery.turns) {
                    if (sent.isNotEmpty()) {
                        rejectedOpen = true
                        trust.value = HostTrustState.Snapshot(reason)
                        throw HostTrustFailure(reason)
                    }
                    val response =
                        """{"kind":"accepted","requestId":"$REQUEST_PLACEHOLDER"}""" + "\n" +
                            """{"kind":"settled","requestId":"$REQUEST_PLACEHOLDER","text":"original reply"}""" + "\n"
                    ScriptedTransport(sent, response)
                }
            try {
                withTimeout(5_000) {
                    val chat = ChatController(client, drafts, scope, trust, recovery)
                    chat.select(session.terminal.id)
                    chat.state.first { it.draft?.editable == true }
                    assertTrue(chat.editDraft(session, "original prompt"))
                    chat.send(session)
                    val completed = chat.state.first { it.phase is Phase.Settled && it.option?.chat == advanced }
                    assertTrue(chat.editDraft(advanced, "follow up"))
                    chat.send(advanced)
                    val blocked = chat.state.first { it.trustFailure == reason && it.phase == completed.phase }
                    assertTrue(rejectedOpen)
                    assertEquals("follow up", blocked.draft?.text)

                    live.cancelAndJoin()
                    trust.value = HostTrustState.Snapshot()
                    val freshScope = CoroutineScope(coroutineContext + lifetime)
                    var freshOpens = 0
                    val freshClient =
                        PiSessionClient(advanced, freshScope, turns = recovery.turns) {
                            freshOpens++
                            error("unexpected Pi traffic")
                        }
                    val fresh = ChatController(freshClient, drafts, freshScope, trust, recovery)
                    val reattached = fresh.state.first { it.option?.chat == advanced && it.draft?.editable == true }
                    assertEquals(Phase.Settled("original reply", TextCompleteness.Unknown), reattached.phase)
                    assertEquals("follow up", reattached.draft?.text)
                    assertTrue(reattached.canSend)
                    assertEquals(1, sent.size)
                    assertEquals(0, freshOpens)
                }
            } finally {
                lifetime.cancelAndJoin()
            }
        }

    @Test
    fun rollingBackAnUnsentPromptDoesNotReplaceANewerCheckpoint() {
        val checkpoints = PiTurnCheckpoints()
        checkpoints.start(session, request, "original")
        checkpoints.settle(ChatRun.Settled(session, request, ChatText("original reply"), TextCompleteness.Unknown))
        val previous = checkNotNull(checkpoints.start(session, request, "failed"))
        checkpoints.start(session, request, "newer")

        checkpoints.rollbackUnsent(session.key, "failed", previous)

        assertEquals("newer", (checkpoints[session.key] as PiTurnCheckpoint.Interrupted).token)
    }

    @Test
    fun lostAckRecoversByStatusWithoutResubmitting() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client = client(sent, listOf("", status("answer")))
            assertEquals(SendOutcome.Unknown, client.send(session, request, "prompt"))
            client.reconnect(session.copy(process = session.process.copy(startTicks = "101")))
            client.reconnect(session.copy(session = PiSessionId("replacement")))
            assertTrue(client.runs.value[session.key] is ChatRun.Interrupted)
            assertEquals(1, sent.size)

            client.reconnect(session)
            assertEquals("answer", (client.runs.value[session.key] as ChatRun.Settled).text.value)
            assertEquals(2, sent.size)
            assertTrue(sent[0].contains("\"op\":\"prompt-v4\""))
            val token = tokenField.find(sent[0])!!.groupValues[1]
            assertEquals("""{"op":"status","version":4,"requestId":"r1","token":"$token"}""" + "\n", sent[1])
            client.reconnect(session)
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
                    "wrong version" to valid.replace("\"version\":4", "\"version\":2"),
                    "wrong version type" to valid.replace("\"version\":4", "\"version\":\"4\""),
                    "incomplete response" to valid.trimEnd(),
                    "multiple records" to valid + valid,
                )
            for ((fault, response) in invalid) {
                val sent = mutableListOf<String>()
                val client = client(sent, listOf("", response))
                assertEquals(SendOutcome.Unknown, client.send(session, request, "prompt"))
                val interrupted = client.runs.value[session.key]
                client.reconnect(session)
                assertTrue(fault, interrupted is ChatRun.Interrupted)
                assertEquals(fault, interrupted, client.runs.value[session.key])
                assertTrue(client.send(session, request, "prompt") is SendOutcome.Rejected)
                assertEquals(2, sent.size)
                assertEquals(1, sent.count { it.contains("\"op\":\"prompt-v4\"") })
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
            assertTrue(client.runs.value[session.key] is ChatRun.Interrupted)
        }

    @Test
    fun malformedMissingAndOversizedRecordsRemainUnknown() =
        runBlocking {
            for (response in listOf("not json\n", "{\"kind\":\"accepted\"}\n", "x".repeat(397_313) + "\n", "{\"kind\":\"accepted\"}")) {
                val sent = mutableListOf<String>()
                val client = client(sent, listOf(response))
                assertEquals(SendOutcome.Unknown, client.send(session, request, "prompt"))
                assertTrue(client.runs.value[session.key] is ChatRun.Interrupted)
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
            assertEquals("partial", (client.runs.value[session.key] as ChatRun.Interrupted).text.value)
            client.reconnect(session)
            assertEquals("partial", (client.runs.value[session.key] as ChatRun.Interrupted).text.value)
            client.reconnect(session)
            assertEquals("partial complete", (client.runs.value[session.key] as ChatRun.Settled).text.value)
            assertEquals(1, sent.count { it.contains("\"op\":\"prompt-v4\"") })
        }

    @Test
    fun unsettledOrMissingStatusCannotSettleAnInterruptedRun() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client = client(sent, listOf("", status("", phase = "accepted"), ""))
            assertEquals(SendOutcome.Unknown, client.send(session, request, "prompt"))
            client.reconnect(session)
            assertTrue(client.runs.value[session.key] is ChatRun.Interrupted)
            client.reconnect(session)
            assertTrue(client.runs.value[session.key] is ChatRun.Interrupted)
            assertEquals(1, sent.count { it.contains("\"op\":\"prompt-v4\"") })
        }

    @Test
    fun staleSendRefreshesWithoutWritingUntilAnotherSend() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client =
                client(
                    sent,
                    listOf(
                        staleIdentity,
                        attachment(currentIdentity),
                        """{"kind":"accepted","requestId":"r2"}
{"kind":"settled","requestId":"r2","text":"ok"}
""",
                    ),
                )
            assertEquals(SendOutcome.Stale, client.send(session, request, "prompt"))
            assertEquals(null, client.runs.value[session.key])
            val refreshed = session.copy(leaf = BranchLeafId("advanced"))
            assertEquals(
                refreshed,
                client.sessions.value
                    .single()
                    .chat,
            )
            assertEquals(SendOutcome.Stale, client.send(session, RequestId("old-cursor"), "prompt"))
            assertEquals(2, sent.size)
            assertTrue(sent.first().contains("\"op\":\"prompt-v4\""))
            assertEquals("""{"op":"identity"}""" + "\n", sent.last())
            assertEquals(SendOutcome.Accepted, client.send(refreshed, RequestId("r2"), "prompt"))
            assertTrue(sent.last().contains("\"attachPermit\":\"$permit\""))
        }

    @Test
    fun staleSendDoesNotAdoptDifferentStableTargetOrUnavailablePermit() =
        runBlocking {
            val changes =
                listOf(
                    attachment(currentIdentity.replace("42", "43")),
                    attachment(currentIdentity.replace("100", "101")),
                    attachment(currentIdentity.replace("\"pi\"", "\"other\"")),
                    """{"kind":"identity","identity":$currentIdentity}""" + "\n",
                )
            for (changed in changes) {
                val sent = mutableListOf<String>()
                val client = client(sent, listOf(staleIdentity, changed))
                assertEquals(SendOutcome.Stale, client.send(session, request, "prompt"))
                assertEquals(
                    session,
                    client.sessions.value
                        .single()
                        .chat,
                )
                assertEquals(2, sent.size)
                assertEquals("""{"op":"identity"}""" + "\n", sent.last())
            }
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
            assertTrue(client.runs.value[session.key] is ChatRun.Interrupted)
        }

    @Test
    fun disconnectCancelsAndClosesStatusHelper() =
        runBlocking {
            val owner = Job(coroutineContext[Job])
            val scope = CoroutineScope(coroutineContext + owner)
            val reading = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            val sent = mutableListOf<String>()
            var opens = 0
            val client =
                PiSessionClient(session, scope) {
                    val delegate = ScriptedTransport(sent, "")
                    if (++opens == 1) {
                        delegate
                    } else {
                        object : ByteStreamTransport by delegate {
                            override suspend fun read(
                                destination: ByteArray,
                                offset: Int,
                                length: Int,
                            ): Int {
                                reading.complete(Unit)
                                awaitCancellation()
                            }

                            override fun close() {
                                closed.complete(Unit)
                            }
                        }
                    }
                }
            assertEquals(SendOutcome.Unknown, client.send(session, request, "prompt"))
            val checking = async { client.reconnect(session) }
            reading.await()
            owner.cancelAndJoin()
            assertTrue(closed.isCompleted)
            checking.cancelAndJoin()
            assertEquals(1, sent.count { it.contains("\"op\":\"prompt-v4\"") })
            assertEquals(1, sent.count { it.contains("\"op\":\"status\"") })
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
            assertEquals(null, client.runs.value[session.key])
            assertEquals(SendOutcome.Rejected("run in progress or unconfirmed"), client.send(session, RequestId("r2"), "other"))
            client.reconnect(session)
            assertEquals(1, opens)
            assertTrue(sent.isEmpty())
            release.complete(Unit)
            assertEquals(SendOutcome.Accepted, send.await())
            assertTrue(sent.single().contains("\"op\":\"prompt-v4\""))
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
            client.reconnect(session)
            assertEquals(1, opens)
            assertTrue(client.runs.value[session.key] is ChatRun.Receiving)
            assertTrue(!closed)
            disconnect.complete(Unit)
            yield()
            assertTrue(client.runs.value[session.key] is ChatRun.Interrupted)
            client.reconnect(session)
            assertTrue(closed)
            assertEquals("recovered", (client.runs.value[session.key] as ChatRun.Settled).text.value)
            assertEquals(1, sent.count { it.contains("\"op\":\"prompt-v4\"") })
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
            assertEquals(null, client.runs.value[session.key])
            assertEquals(SendOutcome.Stale, client.send(session, request, "again"))
        }

    @Test
    fun promptOpenReportsHostTrustFailureWithoutStartingAnUnconfirmedRun() {
        for (reason in HostTrustFailure.Reason.entries) {
            val failure =
                assertThrows(HostTrustFailure::class.java) {
                    runBlocking {
                        val client = PiSessionClient(session, this) { throw HostTrustFailure(reason) }
                        try {
                            client.send(session, request, "draft")
                        } finally {
                            assertEquals(null, client.runs.value[session.key])
                        }
                    }
                }
            assertEquals(reason, failure.reason)
        }
    }

    @Test
    fun readFailureAfterPromptWriteDoesNotBecomeAnOpenerRejection() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client =
                PiSessionClient(session, this) {
                    object : ByteStreamTransport by ScriptedTransport(sent, "") {
                        override suspend fun read(
                            destination: ByteArray,
                            offset: Int,
                            length: Int,
                        ): Int = throw HostTrustFailure(HostTrustFailure.Reason.CHANGED)
                    }
                }
            assertEquals(SendOutcome.Unknown, client.send(session, request, "draft"))
            assertTrue(client.runs.value[session.key] is ChatRun.Interrupted)
            assertTrue(client.send(session, RequestId("r2"), "draft") is SendOutcome.Rejected)
            assertTrue(sent.single().contains("\"op\":\"prompt-v4\""))
        }

    @Test
    fun staleAttachmentRefreshReportsTrustFailureWithoutLeavingAnUnconfirmedRun() =
        runBlocking {
            val sent = mutableListOf<String>()
            val client =
                PiSessionClient(session, this) {
                    if (sent.isNotEmpty()) throw HostTrustFailure(HostTrustFailure.Reason.CHANGED)
                    ScriptedTransport(sent, staleIdentity)
                }
            val failure =
                try {
                    client.send(session, request, "draft")
                    error("expected a trust failure")
                } catch (failure: HostTrustFailure) {
                    failure
                }
            assertEquals(HostTrustFailure.Reason.CHANGED, failure.reason)
            assertEquals(null, client.runs.value[session.key])
            val option = client.sessions.value.single()
            assertEquals(session, option.chat)
            assertTrue(sent.single().contains("\"op\":\"prompt-v4\""))
        }

    @Test
    fun trustFailureDuringStatusPreservesUnconfirmedRunWithoutReplayingPrompt() =
        runBlocking {
            val sent = mutableListOf<String>()
            var blocked = false
            val client =
                PiSessionClient(session, this) {
                    if (blocked) throw HostTrustFailure(HostTrustFailure.Reason.CHANGED)
                    ScriptedTransport(sent, if (sent.isEmpty()) "" else status("recovered"))
                }
            assertEquals(SendOutcome.Unknown, client.send(session, request, "draft"))
            val unconfirmed = client.runs.value[session.key]
            assertTrue(unconfirmed is ChatRun.Interrupted)
            blocked = true
            val failure =
                try {
                    client.reconnect(session)
                    error("expected a trust failure")
                } catch (failure: HostTrustFailure) {
                    failure
                }
            assertEquals(HostTrustFailure.Reason.CHANGED, failure.reason)
            assertEquals(unconfirmed, client.runs.value[session.key])
            assertTrue(client.send(session, RequestId("r2"), "draft") is SendOutcome.Rejected)
            assertTrue(sent.single().contains("\"op\":\"prompt-v4\""))
            blocked = false
            client.reconnect(session)
            assertEquals("recovered", (client.runs.value[session.key] as ChatRun.Settled).text.value)
            assertTrue(sent.last().contains("\"op\":\"status\""))
            assertEquals(2, sent.size)
        }

    @Test
    fun failedPromptOpenDoesNotCreateAnUncertainRunOrCheckpoint() =
        runBlocking {
            val checkpoints = PiTurnCheckpoints()
            var opens = 0
            val client =
                PiSessionClient(session, this, turns = checkpoints) {
                    opens++
                    throw IOException("pre-admission phase timed out")
                }
            assertEquals(SendOutcome.NotAdmitted, client.send(session, request, "prompt"))
            assertEquals(null, client.runs.value[session.key])
            assertEquals(null, checkpoints[session.key])
            assertEquals(1, opens)
        }

    @Test
    fun cancelledCallerCannotSendAfterItsPromptOpenResumes() =
        runBlocking {
            val checkpoints = PiTurnCheckpoints()
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val written = mutableListOf<String>()
            val client =
                PiSessionClient(session, this, turns = checkpoints) {
                    entered.complete(Unit)
                    release.await()
                    ScriptedTransport(written, "")
                }
            val send = async { client.send(session, request, "must not be sent") }
            entered.await()
            send.cancelAndJoin()
            release.complete(Unit)
            yield()
            assertTrue("A cancelled pending caller cannot leave a detached prompt write", written.isEmpty())
            assertEquals(null, checkpoints[session.key])
        }

    @Test
    fun cancellationAfterPromptWriteDoesNotCancelItsSessionWorker() =
        runBlocking {
            val checkpoints = PiTurnCheckpoints()
            val reading = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val sent = mutableListOf<String>()
            val client =
                PiSessionClient(session, this, turns = checkpoints) {
                    val delegate = ScriptedTransport(sent, "")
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
                    }
                }
            val send = async { client.send(session, request, "one prompt") }
            reading.await()
            send.cancelAndJoin()
            assertEquals(1, sent.size)
            assertEquals(null, client.runs.value[session.key])
            release.complete(Unit)
            val interrupted = client.runs.first { it[session.key] is ChatRun.Interrupted }
            assertEquals(request, interrupted[session.key]?.request)
            assertTrue(checkpoints[session.key] is PiTurnCheckpoint.Interrupted)
            assertTrue(client.send(session, RequestId("retry"), "must not replay") is SendOutcome.Rejected)
            assertEquals(1, sent.size)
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
    private val permit = "12345678-1234-4123-8123-123456789abc"
    private val staleIdentity = """{"kind":"error","error":"stale identity"}""" + "\n"

    private fun attachment(identity: String) = """{"kind":"identity","identity":$identity,"attachPermit":"$permit"}""" + "\n"

    private fun status(
        text: String,
        phase: String = "settled",
    ): String {
        val original = """{"pid":42,"startTicks":"100","sessionId":"pi","leafId":"leaf"}"""
        val kind = if (phase == "settled") "settled" else "status"
        return """{"kind":"$kind","version":4,"requestId":"r1","token":"$TOKEN_PLACEHOLDER","phase":"$phase","text":"$text",""" +
            """"acceptedIdentity":$original,"settledIdentity":$currentIdentity}""" + "\n"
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
private const val REQUEST_PLACEHOLDER = "test-request-placeholder"
private val requestField = Regex("\"requestId\":\"([^\"]+)\"")
private val tokenField = Regex("\"token\":\"([^\"]+)\"")

private fun settlementFields(sent: List<String>): String {
    val prompt = sent.last { it.contains("\"op\":\"prompt-v4\"") }
    val identity = Regex("\"expected\":(\\{[^}]+})").find(prompt)!!.groupValues[1]
    val leaf = Regex("\"leafId\":\"([^\"]+)\"").find(identity)!!.groupValues[1]
    val next = if (leaf == "advanced") "advanced2" else "advanced"
    val settled = identity.replace("\"leafId\":\"$leaf\"", "\"leafId\":\"$next\"")
    return "\"acceptedIdentity\":$identity,\"settledIdentity\":$settled"
}

private val streamKind = Regex("\"kind\":\"(accepted|delta|settled)\",(?=\"requestId\")")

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
        val request =
            requestField
                .find(sent.last())
                ?.groupValues
                ?.get(1)
                .orEmpty()
        streamKind
            .replace(
                response.replace(REQUEST_PLACEHOLDER, request).replace(
                    Regex("(\\{\"kind\":\"settled\",\"requestId\":\"[^\"]+\",\"text\":\"[^\"]*\")(})"),
                    "$1,SETTLEMENT_FIELDS$2",
                ),
            ) {
                "${it.value}\"version\":4,\"token\":\"$token\","
            }.replace(TOKEN_PLACEHOLDER, token)
            .let { if ("SETTLEMENT_FIELDS" in it) it.replace("SETTLEMENT_FIELDS", settlementFields(sent)) else it }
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
