package jp.ydog.kelpi.hoststorage

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.kelpi.host.SetupInput
import jp.ydog.kelpi.host.StructuredTerminalAddress
import jp.ydog.kelpi.keys.SshKey
import jp.ydog.kelpi.persistence.DraftOwners
import jp.ydog.kelpi.persistence.DraftPersistence
import jp.ydog.kelpi.persistence.HostProfileId
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.CoreReplies
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.session.ForegroundConnection.Command
import jp.ydog.kelpi.session.ForegroundConnection.Status
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.setup.SetupDraft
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
import java.io.IOException
import java.nio.file.Files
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
            val expected = SavedHostOwner.ProfileSummary(id, "example.org", 22, "user", fingerprint, null)
            assertEquals(expected, owner.profileSummary())
            val restored = owner()
            assertEquals(id, restored.load())
            assertEquals(expected, restored.profileSummary())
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
            assertNull(owner.profileSummary())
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
    fun `saved structured terminal survives reload`() =
        ownerTest {
            val owner = owner()
            assertNull(owner.load())
            val input = setupInput("box/t1")
            val id = checkNotNull(checkNotNull(owner.setup())(input))
            assertEquals("box/t1", checkNotNull(profiles.load(id)).structuredTerminal?.value)
            val restored = owner()
            assertEquals(id, restored.load())
            assertEquals(StructuredTerminalAddress("box/t1"), checkNotNull(restored.profileSummary()).structuredTerminal)
        }

    @Test
    fun `addressless profile and drafts survive reload until confirmed removal`() =
        ownerTest {
            val (id) = create(owner())
            draft(id).write(session, "keep this draft")
            val restored = owner { _, _ -> error("Loading the saved host must not connect") }
            assertEquals(id, restored.load())
            assertNull(checkNotNull(restored.profileSummary()).structuredTerminal)
            assertNull(restored.setup())
            assertNull(checkNotNull(profiles.load(id)).structuredTerminal)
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
    fun `replacement UI shares the live chat and restoring after EOF never opens again`() =
        ownerTest {
            val transports = mutableListOf<CoreReplies>()
            val owner = owner { _, _ -> CoreReplies().also(transports::add) }
            val (id) = create(owner)
            val observer = checkNotNull(owner.observe(id))
            assertEquals(Status.DISCONNECTED, observer.first().summary.status)
            assertTrue(transports.isEmpty())

            val live = checkNotNull(checkNotNull(owner.connect(id)).first { it.live != null }.live)
            val terminal = TerminalId("term")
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
            observer.first { it.summary.status == Status.FAILED }
            assertNull(live.terminal)
            val afterEof = checkNotNull(owner.observe(id)).first()
            assertEquals(Status.FAILED, afterEof.summary.status)
            assertNull(afterEof.live)
            assertEquals(1, transports.size)
            owner.connect(id)
            val next = checkNotNull(observer.first { it.live != null }.live)
            assertNotEquals(live.chat, next.chat)
            assertNull(next.chat.state.value.option)
            assertEquals(2, transports.size)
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
        private val credential by lazy { SshKey.generate() }
        private val sampleProfile = HostProfile("example.org", 22, "user", byteArrayOf(1), byteArrayOf(2))

        private fun setupInput(terminal: String = ""): SetupInput =
            checkNotNull(
                SetupDraft(hasTerminalRenderer = true)
                    .apply {
                        host = "example.org"
                        structuredTerminal = terminal
                        username = "user"
                        hostKey = credentialKeyLine
                        credential = Companion.credential
                        confirmed = true
                    }.consume(),
            )

        private val credentialKeyLine get() = credential.authorizedKey
    }
}
