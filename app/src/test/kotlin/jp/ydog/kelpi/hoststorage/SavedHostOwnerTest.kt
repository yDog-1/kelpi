package jp.ydog.kelpi.hoststorage

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.keys.SshKey
import jp.ydog.kelpi.persistence.DraftOwners
import jp.ydog.kelpi.persistence.DraftPersistence
import jp.ydog.kelpi.persistence.HostProfileId
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.CoreReplies
import jp.ydog.kelpi.session.ForegroundConnection
import jp.ydog.kelpi.session.ForegroundConnection.Command
import jp.ydog.kelpi.session.ForegroundConnection.Phase
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.setup.SetupDraft
import jp.ydog.kelpi.setup.SetupInput
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import javax.crypto.KeyGenerator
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
                    assertEquals(Phase.Closed, state.value.phase)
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
            Files.delete(obstruction)
            assertEquals(keep, owner.load())
            assertEquals(emptyList<UUID>(), profiles.pendingRemovalIds())
        }

    @Test
    fun `failed confirmed removal stays closed until the same operation can finish`() =
        ownerTest {
            val owner = owner()
            val (id, staleSave) = create(owner)
            val obstruction = Files.createDirectory(directory.resolve("$id.new"))
            expectIOException { owner.removeConfirmed(id) }
            assertEquals(listOf(id), profiles.pendingRemovalIds())
            assertNull(owner.connect(id))
            assertNull(owner.setup())
            assertNull(owner.launchChat(id) { error("failed removal admitted a draft grant") })
            assertNull(staleSave(setupInput()))
            Files.delete(obstruction)
            assertTrue(owner.removeConfirmed(id))
            assertNull(owner.load())
            assertEquals(emptyList<UUID>(), profiles.pendingRemovalIds())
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
            assertArrayEquals(input.hostKey.blob(), reloaded.trustedHostKey())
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
            val old = state.first { it.phase is Phase.Ready }.phase as Phase.Ready
            owner.disconnect(id)
            assertTrue(transports.single().closed)
            assertEquals("not yet sent", draft(id).read(session))
            assertTrue(purged.isEmpty())
            assertEquals(id, owner.load())
            assertEquals(1, transports.size)
            owner.connect(id)
            val current = state.first { it.phase is Phase.Ready }.phase as Phase.Ready
            assertNotEquals(old.client, current.client)
            assertNull(current.client.currentRun.value)
            assertEquals("not yet sent", draft(id).read(session))
            assertEquals(2, transports.size)
            owner.removeConfirmed(id)
            try {
                current.client.reconnect()
                error("retired client admitted reconnect")
            } catch (_: CancellationException) {
            }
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
        open: suspend (HostProfile, Command) -> ByteStreamTransport = { _, _ -> error("unexpected open") },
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
        return SavedHostOwner(profiles, drafts, this, open, dispatcher, save)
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
                SetupDraft()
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
