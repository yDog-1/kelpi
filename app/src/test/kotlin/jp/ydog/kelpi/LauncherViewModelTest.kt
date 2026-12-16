package jp.ydog.kelpi

import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.hoststorage.HostProfileStore
import jp.ydog.kelpi.hoststorage.SavedHostOwner
import jp.ydog.kelpi.keys.SshKey
import jp.ydog.kelpi.persistence.DraftOwners
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.CoreReplies
import jp.ydog.kelpi.session.ForegroundConnection.Status
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.setup.SetupDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.UUID
import javax.crypto.KeyGenerator

class LauncherViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `stale removal reveals the replacement without opening it`() =
        launcherTest {
            val initial = saveHost()
            val launcher = launcher()
            assertEquals(initial, launcher.settled().id)
            assertTrue(owner.removeConfirmed(initial))
            val replacement = saveHost()
            draft(replacement).write(session, "keep this draft")

            launcher.remove()

            val state = launcher.settled()
            assertNull(state.pendingRemoval)
            assertNull(state.error)
            assertEquals(replacement, state.id)
            assertEquals(replacement, state.profile?.id)
            assertEquals(Status.DISCONNECTED, state.access?.summary?.status)
            assertEquals("keep this draft", draft(replacement).read(session))

            launcher.retryLoad()
            assertTrue(launcher.state.value.loading)
            launcher.connect()
            launcher.settled()
            assertEquals(Status.DISCONNECTED, checkNotNull(owner.summary(replacement)).first().status)
            assertTrue(opens.isEmpty())
            launcher.connect()
            launcher.state.first { it.access?.summary?.status == Status.READY }
            assertEquals(listOf(replacement), opens)
        }

    @Test
    fun `failed removal shows real pending cleanup and retry purges the host`() =
        launcherTest {
            val id = saveHost()
            draft(id).write(session, "remove this draft")
            val launcher = launcher()
            assertEquals(id, launcher.settled().id)
            val obstruction = Files.createDirectory(directory.resolve("$id.new"))

            launcher.remove()

            val pending = launcher.settled()
            assertPending(pending, id)
            assertNull(pending.profile)
            assertNull(pending.access)
            assertEquals(listOf(id), profiles.pendingRemovalIds())
            Files.delete(obstruction)
            launcher.retryRemoval()

            assertEmpty(launcher.settled())
            assertTrue(profiles.pendingRemovalIds().isEmpty())
            assertNull(profiles.load(id))
            assertNull(draft(id).read(session))
            assertTrue(opens.isEmpty())
        }

    @Test
    fun `stale retry returns to setup when cleanup already finished`() =
        launcherTest {
            val pending = seedPendingRemoval()
            val launcher = launcher()
            assertPending(launcher.settled(), pending)
            Files.delete(directory.resolve("$pending.new"))
            assertTrue(owner.retryPendingRemoval())

            launcher.retryRemoval()

            assertEmpty(launcher.settled())
            assertTrue(opens.isEmpty())
        }

    @Test
    fun `stale retry does not remove a different pending host`() =
        launcherTest {
            val pending = seedPendingRemoval()
            val launcher = launcher()
            assertPending(launcher.settled(), pending)
            Files.delete(directory.resolve("$pending.new"))
            assertTrue(owner.retryPendingRemoval())
            val next = seedPendingRemoval()
            val current = launcher()
            assertPending(current.settled(), next)
            Files.delete(directory.resolve("$next.new"))

            launcher.retryRemoval()

            assertPending(launcher.settled(), next)
            assertEquals(listOf(next), profiles.pendingRemovalIds())
            assertTrue(opens.isEmpty())
        }

    @Test
    fun `cancelling a launcher does not publish a reload after the owner finishes draining`() =
        launcherTest {
            val id = saveHost()
            val modelJob = Job(scope.coroutineContext[Job])
            val launcher = LauncherViewModel(owner, CoroutineScope(scope.coroutineContext + modelJob))
            assertEquals(id, launcher.settled().id)
            val entered = CompletableDeferred<Unit>()
            val draining = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            checkNotNull(
                owner.launchChat(id) {
                    try {
                        entered.complete(Unit)
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            draining.complete(Unit)
                            release.await()
                        }
                    }
                },
            )
            try {
                entered.await()
                launcher.remove()
                draining.await()
                assertTrue(launcher.state.value.busy)
                modelJob.cancel()
            } finally {
                release.complete(Unit)
            }
            modelJob.join()

            assertTrue(launcher.state.value.busy)
            assertNull(launcher.state.value.error)
            assertNull(profiles.load(id))
            assertTrue(profiles.pendingRemovalIds().isEmpty())
            assertEmpty(launcher().settled())
            assertTrue(opens.isEmpty())
        }

    private suspend fun LauncherViewModel.settled() = state.first { !it.loading && !it.busy }

    private fun assertPending(
        state: LauncherState,
        id: UUID,
    ) {
        assertNull(state.id)
        assertEquals(id, state.pendingRemoval)
        assertNotNull(state.error)
    }

    private fun assertEmpty(state: LauncherState) {
        assertNull(state.id)
        assertNull(state.pendingRemoval)
        assertNull(state.error)
    }

    private fun launcherTest(test: suspend Fixture.() -> Unit) =
        runBlocking {
            withTimeout(10_000) {
                val job = Job(coroutineContext[Job])
                try {
                    Fixture(CoroutineScope(coroutineContext + job)).test()
                } finally {
                    job.cancelAndJoin()
                }
            }
        }

    private inner class Fixture(
        val scope: CoroutineScope,
    ) {
        val directory = temp.root.toPath().resolve("profiles")
        private val key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
        val profiles = HostProfileStore(directory, { key }, { key })
        private val stores = mutableMapOf<UUID, InMemoryDraftPersistence>()
        val opens = mutableListOf<UUID>()
        val owner =
            SavedHostOwner(
                profiles,
                DraftOwners(scope, Dispatchers.Unconfined) { host -> draft(UUID.fromString(host.value)) },
                scope,
                { id, _ -> CoreReplies().also { opens += id } },
                dispatcher = Dispatchers.Unconfined,
                chatDispatcher = Dispatchers.Unconfined,
            )

        fun draft(id: UUID) = stores.getOrPut(id, ::InMemoryDraftPersistence)

        fun launcher() = LauncherViewModel(owner, CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext[Job])))

        suspend fun saveHost(): UUID {
            assertNull(owner.load())
            return checkNotNull(checkNotNull(owner.setup())(input))
        }

        fun seedPendingRemoval(): UUID {
            val id = UUID.randomUUID()
            profiles.save(id, HostProfile("example.org", 22, "user", byteArrayOf(1), byteArrayOf(2)))
            assertTrue(profiles.beginRemoval(id))
            Files.createDirectory(directory.resolve("$id.new"))
            return id
        }
    }

    companion object {
        private val session = PiSessionId("session")
        private val input by lazy {
            val key = SshKey.generate()
            checkNotNull(
                SetupDraft()
                    .apply {
                        host = "example.org"
                        username = "user"
                        hostKey = key.authorizedKey
                        credential = key
                        confirmed = true
                    }.consume(),
            )
        }
    }
}
