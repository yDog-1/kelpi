package jp.ydog.kelpi.hoststorage

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.herdr.kt.transport.ssh.UnknownHostKeyPolicy
import jp.ydog.kelpi.LauncherViewModel
import jp.ydog.kelpi.chat.DraftStatus
import jp.ydog.kelpi.chat.Phase
import jp.ydog.kelpi.host.SetupInput
import jp.ydog.kelpi.inbox.InboxHost
import jp.ydog.kelpi.inbox.openInboxAgent
import jp.ydog.kelpi.inbox.searchInbox
import jp.ydog.kelpi.keys.SshKey
import jp.ydog.kelpi.persistence.DraftOwners
import jp.ydog.kelpi.persistence.DraftPersistence
import jp.ydog.kelpi.persistence.HostProfileId
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.BridgeReply
import jp.ydog.kelpi.session.CoreReplies
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.session.ForegroundConnection.Command
import jp.ydog.kelpi.session.ForegroundConnection.Status
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.setup.HostKeyCheck
import jp.ydog.kelpi.setup.ObservedHostKey
import jp.ydog.kelpi.setup.SetupDraft
import jp.ydog.kelpi.setup.SshEndpoint
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

class SavedHostOwnerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val directory get() = temp.root.toPath().resolve("profiles")
    private val key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
    private val session = PiSessionId("session")
    private val stores = mutableMapOf<HostProfileId, InMemoryDraftPersistence>()
    private val purged = mutableListOf<HostProfileId>()
    private val profiles get() = HostProfileStore(directory, { key }, { key })

    @Test
    fun `summary observes connection without opening it`() =
        ownerTest {
            var opens = 0
            val owner =
                owner { _, _ ->
                    opens++
                    CoreReplies()
                }
            val (id) = create(owner)
            val fingerprint = SshHostKey.fromBlob(setupInput().hostKeyBlob()).fingerprint
            val expected = SavedHostOwner.ProfileSummary(id, "example.org", 22, "user", fingerprint)
            assertEquals(expected, owner.profileSummary(id))
            val restored = owner()
            assertEquals(id, restored.load())
            assertEquals(expected, restored.profileSummary(id))
            assertNull(owner.summary(UUID.randomUUID()))
            val summary = checkNotNull(owner.summary(id))
            assertEquals(ForegroundConnection.Summary(ForegroundConnection.Status.DISCONNECTED, null), summary.first())
            assertEquals(0, opens)
            owner.connect(id)
            summary.first { it.status == ForegroundConnection.Status.READY }
            assertEquals(1, opens)
            owner.disconnect(id)
            assertEquals(ForegroundConnection.Status.DISCONNECTED, summary.first().status)
        }

    @Test
    fun `confirmed removal blocks before intent and joins a late foreground open and all chat jobs before purge`() =
        ownerTest {
            val disk = PausableDispatch()
            val openEntered = CompletableDeferred<Unit>()
            val releaseOpen = CompletableDeferred<Unit>()
            val transportClosed = CompletableDeferred<Unit>()
            val pipe = CoreReplies()
            val transport =
                object : ByteStreamTransport by pipe {
                    override fun close() {
                        pipe.close()
                        transportClosed.complete(Unit)
                    }
                }
            val owner =
                owner(dispatcher = disk) { _, command ->
                    assertEquals(Command.CORE, command)
                    withContext(NonCancellable) {
                        openEntered.complete(Unit)
                        releaseOpen.await()
                        transport
                    }
                }
            val (id, staleSave) = create(owner)
            draft(id).write(session, "keep until both consumers stop")
            val entered = List(2) { CompletableDeferred<Unit>() }
            val stopping = List(2) { CompletableDeferred<Unit>() }
            val releaseChat = List(2) { CompletableDeferred<Unit>() }
            val chat =
                entered.indices.map { i ->
                    checkNotNull(
                        owner.launchChat(id) {
                            try {
                                entered[i].complete(Unit)
                                awaitCancellation()
                            } finally {
                                withContext(NonCancellable) {
                                    stopping[i].complete(Unit)
                                    releaseChat[i].await()
                                }
                            }
                        },
                    )
                }
            val state = checkNotNull(owner.connect(id))
            openEntered.await()
            entered.forEach { it.await() }

            val earlyIo = disk.pauseNext()
            val removal = async(start = CoroutineStart.UNDISPATCHED) { owner.removeConfirmed(id) }
            try {
                val begin = earlyIo.await()
                try {
                    assertEquals(emptyList<UUID>(), profiles.pendingRemovalIds())
                    assertEquals(listOf(id), profiles.ids())
                    assertEquals(Status.CLOSED, state.first().summary.status)
                    assertBlocked(owner, id, staleSave)
                } finally {
                    begin.run()
                }

                stopping.forEach { it.await() }
                assertEquals(listOf(id), profiles.pendingRemovalIds())
                assertBlocked(owner, id, staleSave)
                assertEquals("keep until both consumers stop", draft(id).read(session))
                assertTrue(Files.exists(directory.resolve(id.toString())))
                releaseChat[0].complete(Unit)
                chat[0].join()
                releaseOpen.complete(Unit)
                transportClosed.await()
                yield()
                assertFalse(removal.isCompleted)
                assertTrue(purged.isEmpty())
            } finally {
                releaseOpen.complete(Unit)
                releaseChat.forEach { it.complete(Unit) }
            }
            assertTrue(removal.await())
            assertTrue(chat.all { it.isCompleted })
            assertNull(draft(id).read(session))
            assertEquals(emptyList<UUID>(), profiles.pendingRemovalIds())
            assertNull(profiles.load(id))
            assertNull(staleSave(setupInput()))
            val (replacement) = create(owner)
            assertNotEquals(id, replacement)
            assertFalse(owner.removeConfirmed(id))
            assertEquals(listOf(replacement), profiles.ids())
        }

    @Test
    fun `startup finishes a marker with no credential file before admitting another saved host`() =
        ownerTest {
            val disk = PausableDispatch()
            val removing = UUID.randomUUID()
            val keep = UUID.randomUUID()
            profiles.save(removing, sampleProfile)
            profiles.save(keep, sampleProfile)
            assertTrue(profiles.beginRemoval(removing))
            Files.delete(directory.resolve(removing.toString()))
            draft(removing).write(session, "remove")
            draft(keep).write(session, "keep")
            val owner = owner(dispatcher = disk)
            val discovery = disk.pauseNext()
            val startup = async(start = CoroutineStart.UNDISPATCHED) { owner.load() }
            try {
                assertNull(owner.connect(keep))
                assertNull(owner.launchChat(keep) { error("startup admitted a draft grant") })
                assertNull(owner.setup())
            } finally {
                discovery.await().run()
            }
            assertEquals(keep, startup.await())
            assertNull(draft(removing).read(session))
            assertEquals("keep", draft(keep).read(session))
            assertEquals(emptyList<UUID>(), profiles.pendingRemovalIds())
            assertEquals(keep, owner.load())
            assertEquals(listOf(HostProfileId(removing.toString())), purged)
        }

    @Test
    fun `failed recovery does not admit another host until the intent can finish`() =
        ownerTest {
            val removing = UUID.randomUUID()
            val keep = UUID.randomUUID()
            profiles.save(removing, sampleProfile)
            profiles.save(keep, sampleProfile)
            assertTrue(profiles.beginRemoval(removing))
            val obstruction = Files.createDirectory(directory.resolve("$removing.new"))
            val owner = owner()
            expectIOException { owner.load() }
            assertNull(owner.connect(keep))
            assertNull(owner.setup())
            assertEquals(listOf(removing), profiles.pendingRemovalIds())
            assertEquals(removing, owner.pendingRemovalId())
            assertNull(owner.load())
            Files.delete(obstruction)
            assertTrue(owner.retryPendingRemoval())
            assertEquals(keep, owner.load())
            assertEquals(emptyList<UUID>(), profiles.pendingRemovalIds())
        }

    @Test
    fun `a fresh caller can discover and retry a failed removal without the form ID`() =
        ownerTest {
            val owner = owner()
            val (id, staleSave) = create(owner)
            val obstruction = Files.createDirectory(directory.resolve("$id.new"))
            draft(id).write(session, "remove with this host")
            expectIOException { owner.removeConfirmed(id) }
            assertEquals(listOf(id), profiles.pendingRemovalIds())

            assertNull(owner.load())
            assertEquals(id, owner.pendingRemovalId())
            assertNull(owner.profileSummary(id))
            assertNull(owner.observe(id))
            assertNull(owner.connect(id))
            assertNull(owner.setup())
            assertNull(owner.launchChat(id) { error("failed removal admitted a draft grant") })
            assertNull(staleSave(setupInput()))
            expectIOException { owner.retryPendingRemoval() }
            assertEquals(id, owner.pendingRemovalId())
            Files.delete(obstruction)
            assertTrue(owner.retryPendingRemoval())
            assertNull(owner.load())
            assertNull(owner.pendingRemovalId())
            assertNull(draft(id).read(session))
            assertFalse(owner.retryPendingRemoval())
            assertEquals(emptyList<UUID>(), profiles.pendingRemovalIds())
            val (replacement) = create(owner)
            assertNotEquals(id, replacement)
        }

    @Test
    fun `keyed retry cannot remove a saved host even with a matching ID`() =
        ownerTest {
            val owner = owner()
            val (id) = create(owner)

            assertFalse(owner.retryPendingRemoval(id))

            assertEquals(id, owner.load())
            assertEquals(listOf(id), profiles.ids())
            assertTrue(profiles.pendingRemovalIds().isEmpty())
        }

    @Test
    fun `failed or ambiguous save requires a reload and cannot overwrite or reuse an attempted ID`() =
        ownerTest {
            val attempted = mutableListOf<UUID>()
            val owner =
                owner(save = { id, profile ->
                    attempted += id
                    if (attempted.size == 2) profiles.save(id, profile)
                    throw IOException("lost result")
                })
            val input = setupInput()
            assertNull(owner.load())
            val firstSave = checkNotNull(owner.setup())
            expectIOException { firstSave(input) }
            assertNull(owner.setup())
            assertNull(firstSave(input))
            assertNull(owner.load())
            val secondSave = checkNotNull(owner.setup())
            assertNull(firstSave(input))
            expectIOException { secondSave(input) }
            assertNull(owner.setup())
            assertNull(secondSave(input))
            assertEquals(2, attempted.distinct().size)
            assertEquals(attempted.last(), owner.load())
            assertEquals(listOf(attempted.last()), profiles.ids())
            assertNull(owner.setup())
            val reloaded = checkNotNull(profiles.load(attempted.last()))
            assertArrayEquals(input.hostKeyBlob(), reloaded.trustedHostKey())
            assertArrayEquals(input.credential.privateKeyPem(), reloaded.privateKey())
        }

    @Test
    fun `reloading an unconfirmed add admits the saved record without replacing a live connection`() =
        ownerTest {
            var unconfirmed: UUID? = null
            val transports = mutableListOf<CoreReplies>()
            val owner =
                owner(
                    save = { id, profile ->
                        val adding = profiles.ids().isNotEmpty()
                        profiles.save(id, profile)
                        if (adding) {
                            unconfirmed = id
                            throw IOException("lost result")
                        }
                    },
                ) { _, command ->
                    if (command != Command.CORE) throw IOException("The test terminal has no Pi socket")
                    CoreReplies().also(transports::add)
                }
            val (first) = create(owner)
            val original = checkNotNull(owner.connect(first)).first { it.live != null }.live
            val add = checkNotNull(owner.setup(addingHost = true))
            expectIOException { add(setupInput()) }
            assertEquals(first, owner.load())
            assertEquals(
                setOf(first, unconfirmed),
                owner
                    .observeSavedHosts()
                    .keys
                    .map { it.id }
                    .toSet(),
            )
            assertTrue(original === checkNotNull(owner.observe(first)).first().live)
            assertFalse(transports.single().closed)
            assertNull(add(setupInput()))
        }

    @Test
    fun `profile and drafts survive reload until confirmed removal`() =
        ownerTest {
            val (id) = create(owner())
            draft(id).write(session, "keep this draft")
            val restored = owner { _, _ -> error("Loading the saved host must not connect") }
            assertEquals(id, restored.load())
            assertEquals(id, restored.profileSummary(id)?.id)
            assertNull(restored.setup())
            assertEquals("keep this draft", draft(id).read(session))

            assertTrue(restored.removeConfirmed(id))
            assertNull(profiles.load(id))
            assertNull(draft(id).read(session))
        }

    @Test
    fun `disconnect retains a saved draft and explicit connect starts without replay`() =
        ownerTest {
            val transports = mutableListOf<CoreReplies>()
            val owner =
                owner { _, command ->
                    assertEquals(Command.CORE, command)
                    CoreReplies().also(transports::add)
                }
            val (id) = create(owner)
            assertTrue(transports.isEmpty())
            checkNotNull(
                owner.launchChat(id) { controller ->
                    controller.load(session)
                    controller.drafts.first { it[session]?.loading == false }
                    assertTrue(controller.edit(session, "not yet sent"))
                    controller.drafts.first { it[session]?.savedRevision == 1L }
                },
            ).join()
            val state = checkNotNull(owner.connect(id))
            val old = checkNotNull(state.first { it.live != null }.live)
            owner.disconnect(id)
            assertTrue(transports.single().closed)
            assertEquals("not yet sent", draft(id).read(session))
            assertTrue(purged.isEmpty())
            assertEquals(id, owner.load())
            assertEquals(1, transports.size)
            owner.connect(id)
            val current = checkNotNull(state.first { it.live != null }.live)
            assertNotEquals(old.chat, current.chat)
            assertNull(old.terminal)
            assertEquals("not yet sent", draft(id).read(session))
            assertEquals(2, transports.size)
            val terminal = checkNotNull(current.terminal)
            val detaching = CompletableDeferred<Unit>()
            val detached = CompletableDeferred<Unit>()
            terminal.ownerScope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        detaching.complete(Unit)
                        detached.await()
                    }
                }
            }
            val removing = async { owner.removeConfirmed(id) }
            try {
                detaching.await()
                assertNull(current.terminal)
                assertNull(state.first().live)
                assertFalse(removing.isCompleted)
                assertTrue(purged.isEmpty())
            } finally {
                detached.complete(Unit)
            }
            assertTrue(removing.await())
            assertEquals(2, transports.size)
        }

    @Test
    fun `replacement UI observes the same live chat until the Core transport is replaced`() =
        ownerTest {
            val transports = mutableListOf<CoreReplies>()
            val owner =
                owner { _, command ->
                    when (command) {
                        Command.CORE -> CoreReplies().also(transports::add)
                        is Command.VerifyPiSocketPath -> throw IOException("The test terminal has no Pi socket")
                        is Command.PiSocket -> error("No verified Pi socket in this fixture")
                        is Command.SavedHistory -> error("Unexpected history read")
                        is Command.Continuation -> throw AssertionError("Unexpected staging command")
                    }
                }
            val (id) = create(owner)
            val observer = checkNotNull(owner.observe(id))
            assertEquals(Status.DISCONNECTED, observer.first().summary.status)
            assertTrue(transports.isEmpty())

            val live = checkNotNull(checkNotNull(owner.connect(id)).first { it.live != null }.live)
            val terminal = TerminalId("term")
            live.chat.state.first { it.sessions.any { row -> row.terminal.id == terminal } }
            live.chat.select(terminal)
            val reattached = checkNotNull(checkNotNull(owner.observe(id)).first().live)
            assertSame(live.chat, reattached.chat)
            val selected =
                reattached.chat.state
                    .first { it.option != null }
                    .option
            assertEquals(terminal, selected?.terminal?.id)
            assertEquals(Status.READY, observer.first().summary.status)

            transports.single().endInput()
            val reconnecting = observer.first { it.summary.status == Status.RECONNECTING }
            assertNull(reconnecting.live)
            assertNull(live.terminal)
            val next = checkNotNull(observer.first { it.live != null }.live)
            assertNotEquals(live.chat, next.chat)
            val nextCatalog = next.chat.state.first { it.sessions.any { row -> row.terminal.id == terminal } }
            assertNull(nextCatalog.option)
            assertEquals(2, transports.size)
        }

    @Test
    fun `two saved hosts isolate prompts, selection, drafts and trust through failure and reconnect`() =
        ownerTest {
            val a = savePeer("a.invalid", credential)
            val b = savePeer("b.invalid", SshKey.generate())
            val peers = listOf(a, b).associateBy { it.host }
            val releaseA = CompletableDeferred<Unit>()
            val timedOut = CompletableDeferred<Unit>()
            val finishReconnect = CompletableDeferred<Unit>()
            var coreOpensA = 0
            var rejectA = false
            val ssh =
                SavedHostSsh(
                    temp.root.toPath().resolve("keys"),
                    profiles::load,
                    HostResolver { listOf(InetAddress.getLoopbackAddress()) },
                    connectSocket = { config, _, _, _ ->
                        val peer = peers.getValue(config.host)
                        assertEquals(UnknownHostKeyPolicy.REJECT, config.hostKeys.unknownKeyPolicy)
                        assertEquals(listOf(peer.pin), config.hostKeys.store.keys(config.host, config.port))
                        assertEquals(SOCKET_PATH, config.socketPath)
                        peer.bridge { if (peer === a) releaseA.await() }
                    },
                    connect = { config, _, _, _ ->
                        val peer = peers.getValue(config.host)
                        assertEquals(UnknownHostKeyPolicy.REJECT, config.hostKeys.unknownKeyPolicy)
                        assertEquals(listOf(peer.pin), config.hostKeys.store.keys(config.host, config.port))
                        if (config.remoteCommand == listOf("hc", "connect")) {
                            if (peer === a) {
                                if (rejectA) {
                                    throw SshTransportException.HostKeyRejected(
                                        a.host,
                                        config.port,
                                        "test key change",
                                        SshTransportException.HostKeyRejected.Reason.CHANGED,
                                        IOException("test key change"),
                                    )
                                }
                                when (++coreOpensA) {
                                    2 -> {
                                        timedOut.complete(Unit)
                                        throw SavedHostOpenException(SavedHostOpenException.Reason.OPEN_TIMEOUT)
                                    }

                                    3 -> {
                                        finishReconnect.await()
                                    }
                                }
                            }
                            CoreReplies().also(peer.cores::add)
                        } else {
                            assertEquals(listOf("kelpi-verify-pi-socket", "42"), config.remoteCommand.takeLast(2))
                            socketPathReply()
                        }
                    },
                )
            val owner = owner(open = savedHostOpener(ssh))
            checkNotNull(owner.load())
            assertNull(owner.setup())
            assertNotEquals(owner.profileSummary(a.id)?.fingerprint, owner.profileSummary(b.id)?.fingerprint)
            val accessA = checkNotNull(owner.connect(a.id))
            val accessB = checkNotNull(owner.connect(b.id))
            val liveA = checkNotNull(accessA.first { it.live != null }.live)
            val liveB = checkNotNull(accessB.first { it.live != null }.live)
            val agentA = liveA.selectAgent()
            val agentB = liveB.selectAgent()
            assertEquals(agentA.key, agentB.key)
            val terminalB = checkNotNull(liveB.terminal)

            assertTrue(liveA.chat.editDraft(agentA, "prompt for a"))
            liveA.chat.state.first { it.canSend }
            liveA.chat.send(agentA)
            assertEquals("prompt for a", a.prompt.await())
            assertTrue(liveB.chat.editDraft(agentB, "prompt for b"))
            liveB.chat.state.first { it.canSend }
            liveB.chat.send(agentB)
            assertEquals("prompt for b", b.prompt.await())
            assertEquals("reply from b.invalid", liveB.settledText())
            assertFalse(liveA.chat.state.value.phase is Phase.Settled)
            releaseA.complete(Unit)
            assertEquals("reply from a.invalid", liveA.settledText())

            assertTrue(liveA.chat.editDraft(agentA, "draft a"))
            assertTrue(liveB.chat.editDraft(agentB, "draft b"))
            liveA.chat.state.first { it.draft?.text == "draft a" && it.draft.status == DraftStatus.Saved }
            val beforeB = liveB.chat.state.first { it.draft?.text == "draft b" && it.draft.status == DraftStatus.Saved }
            a.cores.single().endInput()
            timedOut.await()
            assertEquals(Status.RECONNECTING, accessA.first().summary.status)
            assertNull(liveA.terminal)
            assertSame(liveB, accessB.first().live)
            assertSame(terminalB, liveB.terminal)

            finishReconnect.complete(Unit)
            val recoveredA = checkNotNull(accessA.first { it.live != null }.live)
            assertNotEquals(liveA, recoveredA)
            recoveredA.chat.state.first { it.option?.chat?.key == agentA.key && it.draft?.text == "draft a" }
            assertEquals(3, coreOpensA)
            owner.disconnect(a.id)
            assertEquals(Status.DISCONNECTED, accessA.first().summary.status)
            assertTrue(a.cores.all { it.closed })

            rejectA = true
            owner.connect(a.id)
            accessA.first { it.summary.status == Status.DISCONNECTED && it.summary.trustFailure == HostTrustFailure.Reason.CHANGED }
            assertEquals(ForegroundConnection.Summary(Status.READY, null), accessB.first().summary)
            assertSame(liveB, accessB.first().live)
            assertSame(terminalB, liveB.terminal)
            assertFalse(b.cores.single().closed)
            assertEquals(beforeB.option, liveB.chat.state.value.option)
            val currentDraftB = liveB.chat.state.value.draft
            assertEquals("draft b", currentDraftB?.text)
            assertEquals("draft b", draft(b.id).read(agentB.session))
            assertEquals("draft a", draft(a.id).read(agentA.session))
            assertEquals(listOf("prompt for a"), a.prompts)
            assertEquals(listOf("prompt for b"), b.prompts)
        }

    @Test
    fun `observed keys require approval and replacement is explicit and scoped to the saved endpoint`() =
        ownerTest {
            val endpoint = SshEndpoint("example.org", 2222)
            val initial = SshHostKey.fromBlob(setupInput().hostKeyBlob())
            val replacement = SshHostKey.fromBlob(Base64.getDecoder().decode(SshKey.generate().authorizedKey.split(' ')[1]))
            var presented = initial
            var successfulOpens = 0
            val ssh =
                SavedHostSsh(
                    temp.root.toPath().resolve("keys"),
                    profiles::load,
                    HostResolver { listOf(InetAddress.getLoopbackAddress()) },
                    connect = { config, _, _, _ ->
                        assertEquals(endpoint, SshEndpoint(config.host, config.port))
                        assertEquals(UnknownHostKeyPolicy.REJECT, config.hostKeys.unknownKeyPolicy)
                        assertTrue(
                            config.hostKeys.store
                                .keys(config.host, 22)
                                .isEmpty(),
                        )
                        if (config.hostKeys.store.keys(config.host, config.port) != listOf(presented)) {
                            throw SshTransportException.HostKeyRejected(
                                config.host,
                                config.port,
                                presented.fingerprint,
                                SshTransportException.HostKeyRejected.Reason.CHANGED,
                                IOException("test key change"),
                            )
                        }
                        successfulOpens++
                        CoreReplies()
                    },
                )
            val draft =
                SetupDraft().apply {
                    host = endpoint.host
                    port = endpoint.port.toString()
                    username = "user"
                    credential = Companion.credential
                }
            val owner = owner(open = savedHostOpener(ssh))
            assertNull(owner.load())
            val dismissed = checkNotNull(draft.startHostKeyCheck())
            draft.hostKeyCheck.cancel(dismissed)
            assertNull(draft.approve(dismissed, initial))
            val original = checkNotNull(draft.startHostKeyCheck())
            draft.port = "22"
            assertNull(draft.approve(original, initial))
            draft.port = endpoint.port.toString()
            assertNull(draft.approve(original, initial))
            val fresh = checkNotNull(draft.startHostKeyCheck())
            assertNull(draft.approve(original, initial)) // Delayed result while a new dialog is active.
            assertTrue(profiles.ids().isEmpty())
            assertEquals(0, successfulOpens)
            val add = checkNotNull(owner.setup())
            val id = checkNotNull(add(checkNotNull(draft.approve(fresh, initial))))
            assertNull(draft.approve(fresh, initial))
            val sibling = checkNotNull(checkNotNull(owner.setup(addingHost = true))(setupInput()))

            // Reload through a new owner, then connect twice with the stored pin and no approval callback.
            val restored = owner(open = savedHostOpener(ssh))
            restored.load()
            val summary = checkNotNull(restored.summary(id))
            repeat(2) {
                restored.connect(id)
                summary.first { it.status == Status.READY }
                restored.disconnect(id)
            }
            assertEquals(2, successfulOpens)
            assertTrue(restored.setPiSetting(id, null, PiManagementSetting("/home/user/.pi/extensions", enabled = true)))
            val expected = checkNotNull(restored.profileSummary(id))
            val approvedReplacement = ObservedHostKey(endpoint, replacement)
            assertFalse(restored.replaceRejectedKey(expected, approvedReplacement))

            presented = replacement
            restored.connect(id)
            summary.first { it.status == Status.DISCONNECTED && it.trustFailure == HostTrustFailure.Reason.CHANGED }
            // A rejected connection and an unapproved replacement leave the original pin in place.
            assertEquals(2, successfulOpens)
            assertArrayEquals(initial.blob(), profiles.load(id)?.trustedHostKey())
            assertFalse(restored.replaceRejectedKey(expected, approvedReplacement.copy(endpoint = endpoint.copy(port = 22))))
            val replacementCheck = HostKeyCheck()
            val cancelledReplacement = replacementCheck.start(endpoint)
            replacementCheck.cancel(cancelledReplacement)
            val currentReplacement = replacementCheck.start(endpoint)
            assertNull(replacementCheck.approve(cancelledReplacement, replacement))
            val launcher = LauncherViewModel(restored, this)
            launcher.state.first { !it.loading }
            launcher.selectHost(id)
            launcher.loadPiSetting(id)
            launcher.piHosts.first { it[id]?.setting?.enabled == true }
            launcher.replaceRejectedKey(expected, checkNotNull(replacementCheck.approve(currentReplacement, replacement)))
            launcher.state.first { !it.busy && it.profile?.fingerprint == replacement.fingerprint }
            assertNull(launcher.piHosts.first { it[id]?.busy == false }[id]?.setting)
            assertEquals(2, successfulOpens)
            assertArrayEquals(replacement.blob(), profiles.load(id)?.trustedHostKey())
            assertNull(restored.piSetting(id))
            assertArrayEquals(initial.blob(), profiles.load(sibling)?.trustedHostKey())
            assertFalse(restored.replaceRejectedKey(expected, ObservedHostKey(endpoint, initial)))
            val afterReset = owner(open = savedHostOpener(ssh))
            afterReset.load()
            checkNotNull(afterReset.connect(id)).first { it.summary.status == Status.READY }
            assertEquals(3, successfulOpens)
        }

    @Test
    fun `Inbox searches both hosts and never opens a stale row on its lookalike host`() =
        ownerTest {
            val a = savePeer("east.invalid", credential)
            val b = savePeer("west.invalid", credential)
            val peers = listOf(a, b).associateBy { it.id }

            fun core(space: String) =
                CoreReplies(
                    document =
                        """{"spaces":[{"id":"s1","name":"$space","tabs":[{"id":"t","name":"Chat","root":
                        {"id":"p","type":"block","content":{"terminal":"term"}}}]}]}""",
                )
            val cores = mapOf(a.id to core("Research"), b.id to core("Operations"))
            val openedCores = mutableSetOf<UUID>()
            val owner =
                owner { host, command ->
                    when (command) {
                        Command.CORE -> if (openedCores.add(host)) cores.getValue(host) else awaitCancellation()
                        is Command.VerifyPiSocketPath -> socketPathReply()
                        is Command.PiSocket -> peers.getValue(host).bridge { error("Opening an inbox row must not send a prompt") }
                        is Command.SavedHistory -> error("Unexpected history access")
                        is Command.Continuation -> throw AssertionError("Unexpected staging command")
                    }
                }
            val launcher = LauncherViewModel(owner, this)
            launcher.state.first { it.inboxHosts.size == 2 }
            assertTrue(openedCores.isEmpty())
            owner.connect(a.id)
            owner.connect(b.id)
            val hosts = launcher.state.first { state -> state.inboxHosts.values.count { it.readyChat != null } == 2 }.inboxHosts

            suspend fun entries(host: InboxHost) =
                checkNotNull(host.readyChat).let { chat ->
                    val view =
                        chat.state.first { state ->
                            state.groups.any { it.sessions.any { option -> option.chat != null } } &&
                                state.groups.size > 1
                        }
                    val rows = checkNotNull(chat.inbox).rows.first { it.any { row -> !row.stale } }
                    host.entries(view, rows)
                }
            val rows = hosts.values.flatMap { entries(it) }
            val both = searchInbox(rows, " TERM ")
            assertEquals(setOf(a.id, b.id), both.map { it.key.host }.toSet())
            assertEquals(1, both.map { it.key.agent }.distinct().size)
            val east = searchInbox(rows, "research").single().key
            val west = searchInbox(rows, "operations").single().key
            assertEquals(a.id, east.host)
            assertEquals(b.id, west.host)
            assertEquals(east, searchInbox(rows, "east.invalid").single().key)
            assertEquals(west, searchInbox(rows, "west.invalid").single().key)
            assertTrue(searchInbox(rows, "not present").isEmpty())
            for (key in listOf(east, west)) {
                val chat = checkNotNull(openInboxAgent(hosts, key))
                assertSame(hosts.getValue(key.host).readyChat, chat)
                assertEquals(
                    key.agent,
                    chat.state
                        .first { it.option != null }
                        .option
                        ?.chat
                        ?.key,
                )
            }

            cores.getValue(a.id).endInput()
            val afterLoss =
                launcher.state
                    .first {
                        it.inboxHosts[a.id]
                            ?.access
                            ?.summary
                            ?.status == Status.RECONNECTING
                    }.inboxHosts
            val healthyRows = afterLoss.values.filter { it.readyChat != null }.flatMap { entries(it) }
            assertEquals(west, searchInbox(healthyRows, "term").single().key)
            assertSame(hosts.getValue(b.id).readyChat, openInboxAgent(afterLoss, west))
            assertNull(openInboxAgent(afterLoss, east))
            assertNull(openInboxAgent(hosts, east)) // Even a click from before the access update fails closed.
            assertTrue(peers.values.all { it.prompts.isEmpty() })
        }

    private suspend fun ForegroundConnection.Live.settledText(): String {
        val view = chat.state.first { it.phase is Phase.Settled }
        return (view.phase as Phase.Settled).text
    }

    private suspend fun ForegroundConnection.Live.selectAgent(): LiveSession {
        val view = chat.state.first { it.sessions.any { row -> row.chat != null } }
        val agent = checkNotNull(view.sessions.single().chat)
        assertTrue(chat.selectAgent(agent.key))
        chat.state.first { it.option?.chat == agent && it.draft?.editable == true }
        return agent
    }

    private fun savePeer(
        host: String,
        key: SshKey,
    ): SavedPeer {
        val id = UUID.randomUUID()
        val blob = Base64.getDecoder().decode(key.authorizedKey.split(' ')[1])
        profiles.save(id, HostProfile(host, 22, "user", blob, credential.privateKeyPem()))
        return SavedPeer(id, host, SshHostKey.fromBlob(blob))
    }

    private class SavedPeer(
        val id: UUID,
        val host: String,
        val pin: SshHostKey,
    ) {
        val cores = mutableListOf<CoreReplies>()
        val prompt = CompletableDeferred<String>()
        val prompts = mutableListOf<String>()
        private var leaf = 0
        private val identity get() = """{"pid":42,"startTicks":"100","sessionId":"same-agent","leafId":"leaf-$leaf"}"""

        fun bridge(beforeReply: suspend () -> Unit) =
            BridgeReply { request ->
                when (request.getValue("op").jsonPrimitive.content) {
                    "identity" -> {
                        """{"kind":"identity","bridge":"kelpi-streamlocal-v1","version":4,"terminal":"term","identity":$identity}"""
                    }

                    "prompt-v4" -> {
                        val text = request.getValue("text").jsonPrimitive.content
                        prompts += text
                        prompt.complete(text)
                        beforeReply()
                        val original = identity
                        leaf++
                        val correlation = """"version":4,"requestId":${request["requestId"]},"token":${request["token"]}"""
                        """{"kind":"accepted",$correlation}""" + "\n" +
                            """{"kind":"settled",$correlation,"text":"reply from $host","acceptedIdentity":$original,"settledIdentity":$identity}"""
                    }

                    else -> {
                        error("Unexpected Pi operation on $host")
                    }
                }
            }
    }

    private fun socketPathReply(): ByteStreamTransport =
        object : ByteStreamTransport {
            private val input = ByteArrayInputStream("$SOCKET_PATH\n".encodeToByteArray())

            override suspend fun read(
                destination: ByteArray,
                offset: Int,
                length: Int,
            ): Int = input.read(destination, offset, length)

            override suspend fun write(
                source: ByteArray,
                offset: Int,
                length: Int,
            ): Int = error("Unexpected write to verification command")

            override fun close() = Unit
        }

    private suspend fun create(owner: SavedHostOwner): Pair<UUID, suspend (SetupInput) -> UUID?> {
        assertNull(owner.load())
        val save = checkNotNull(owner.setup())
        return checkNotNull(save(setupInput())) to save
    }

    private suspend fun assertBlocked(
        owner: SavedHostOwner,
        id: UUID,
        staleSave: suspend (SetupInput) -> UUID?,
    ) {
        assertNull(owner.observe(id))
        assertNull(owner.connect(id))
        assertFalse(owner.retryTrust(id))
        assertNull(owner.setup())
        assertNull(owner.launchChat(id) { error("removing host admitted a draft grant") })
        assertNull(staleSave(setupInput()))
        assertFalse(owner.removeConfirmed(id))
    }

    private fun draft(id: UUID) = stores.getOrPut(HostProfileId(id.toString()), ::InMemoryDraftPersistence)

    private fun CoroutineScope.owner(
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        save: (UUID, HostProfile) -> Unit = profiles::save,
        open: suspend (UUID, Command) -> ByteStreamTransport = { _, _ -> error("unexpected open") },
    ): SavedHostOwner {
        val drafts =
            DraftOwners(this, Dispatchers.Unconfined) { host ->
                object : DraftPersistence by draft(UUID.fromString(host.value)) {
                    override fun clearAll() {
                        purged += host
                        draft(UUID.fromString(host.value)).clear(session)
                    }
                }
            }
        val chatDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        return SavedHostOwner(profiles, drafts, this, open, dispatcher, save, chatDispatcher)
    }

    private fun ownerTest(test: suspend CoroutineScope.() -> Unit) =
        runBlocking {
            withTimeout(10_000) {
                val lifetime = SupervisorJob(coroutineContext[Job])
                try {
                    test(CoroutineScope(coroutineContext + lifetime))
                } finally {
                    lifetime.cancelAndJoin()
                }
            }
        }

    private suspend fun expectIOException(operation: suspend () -> Unit) {
        try {
            operation()
            error("expected an I/O failure")
        } catch (_: IOException) {
        }
    }

    private class PausableDispatch : CoroutineDispatcher() {
        private var paused: CompletableDeferred<Runnable>? = null

        fun pauseNext(): CompletableDeferred<Runnable> = CompletableDeferred<Runnable>().also { paused = it }

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            val next = paused
            paused = null
            if (next == null) block.run() else next.complete(block)
        }
    }

    companion object {
        private const val SOCKET_PATH = "/home/user/.kelpi-pi/42.sock"
        private val credential by lazy { SshKey.generate() }
        private val sampleProfile = HostProfile("example.org", 22, "user", byteArrayOf(1), byteArrayOf(2))

        private fun setupInput(): SetupInput =
            checkNotNull(
                SetupDraft()
                    .apply {
                        host = "example.org"
                        username = "user"
                        hostKey = credentialKeyLine
                        credential = Companion.credential
                        confirmed = true
                    }.consume(),
            )

        private val credentialKeyLine get() = credential.authorizedKey
    }
}
