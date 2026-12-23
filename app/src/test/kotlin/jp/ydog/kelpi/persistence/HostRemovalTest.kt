package jp.ydog.kelpi.persistence

import jp.ydog.kelpi.host.HostRemoval
import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.hoststorage.HostProfileStore
import jp.ydog.kelpi.hoststorage.removalRecords
import jp.ydog.kelpi.session.PiSessionId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import javax.crypto.KeyGenerator

class HostRemovalTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val id = UUID.randomUUID()
    private val other = UUID.randomUUID()
    private val key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
    private val profile = HostProfile("example.org", 22, "user", byteArrayOf(1), byteArrayOf(2))
    private val root get() = temp.root.toPath()
    private val profileDir get() = root.resolve("profiles")
    private val record get() = profileDir.resolve(id.toString())
    private val marker get() = profileDir.resolve("$id.removing")

    @Test
    fun `pending removal stays hidden after restart before and after draft purge`() =
        runBlocking {
            store().save(id, profile)
            store().save(other, profile)
            draft(id).toFile().writeText("remove me")
            draft(other).toFile().writeText("keep me")

            assertInterrupted {
                removal(this, stop = {
                    assertEquals(id, it)
                    assertNull(store().load(id))
                    throw IOException("interrupted before join")
                }).removeConfirmed(id)
            }
            assertEquals("remove me", draft(id).toFile().readText())
            assertUnavailable()

            val joined = CompletableDeferred<Unit>()
            val joinStarted = CompletableDeferred<Unit>()
            val retry =
                async {
                    assertInterrupted {
                        removal(this, stop = {
                            joinStarted.complete(Unit)
                            joined.await()
                        }, afterPurge = { throw IOException("interrupted after purge") }).resume(id)
                    }
                }
            try {
                withTimeout(5_000) { joinStarted.await() }
                assertTrue(Files.exists(draft(id)))
                assertTrue(Files.exists(record))
            } finally {
                joined.complete(Unit)
            }
            retry.await()
            assertFalse(Files.exists(draft(id)))
            assertTrue(Files.exists(record))
            assertUnavailable()

            removal(this).resume(id)
            assertFalse(Files.exists(record))
            assertFalse(Files.exists(marker))
            assertNull(store().load(id))
            assertEquals(emptyList<UUID>(), removal(this).pendingIds())
            removal(this, stop = { error("completed removal must not run again") }).resume(id)
            removal(this, stop = { error("missing profile must not trigger removal") }).removeConfirmed(id)
            assertEquals("keep me", draft(other).toFile().readText())
            assertArrayEquals(profile.privateKey(), store().load(other)?.privateKey())
        }

    @Test
    fun `overlapping requests for one host complete cleanup only once`() =
        runBlocking {
            store().save(id, profile)
            draft(id).toFile().writeText("remove me")
            val joinStarted = CompletableDeferred<Unit>()
            val releaseJoin = CompletableDeferred<Unit>()
            var joins = 0
            val removal =
                removal(
                    this,
                    dispatcher = Dispatchers.Unconfined,
                    stop = {
                        joins++
                        joinStarted.complete(Unit)
                        releaseJoin.await()
                    },
                )

            val first = async { removal.removeConfirmed(id) }
            try {
                withTimeout(5_000) { joinStarted.await() }
                val second = async(start = CoroutineStart.UNDISPATCHED) { removal.resume(id) }
                releaseJoin.complete(Unit)
                withTimeout(5_000) {
                    first.await()
                    second.await()
                }
            } finally {
                releaseJoin.complete(Unit)
            }

            assertEquals(1, joins)
            assertFalse(Files.exists(draft(id)))
            assertNull(store().load(id))
            assertEquals(emptyList<UUID>(), removal.pendingIds())
        }

    @Test
    fun `retry after credential unlink still discovers the intent`() =
        runBlocking {
            store().save(id, profile)
            assertInterrupted { removal(this, stop = { throw IOException() }).removeConfirmed(id) }
            Files.delete(record)

            val restarted = removal(this)
            assertEquals(listOf(id), restarted.pendingIds())
            restarted.resume(id)
            assertEquals(emptyList<UUID>(), restarted.pendingIds())
            assertNull(store().load(id))
        }

    @Test
    fun `confirmed removal deletes corrupt and legacy files without decrypting them`() =
        runBlocking {
            store().save(id, profile)
            val backup = Files.move(record, profileDir.resolve("$id.bak"))
            Files.write(record, byteArrayOf(1))
            val staging = Files.write(profileDir.resolve("$id.new"), byteArrayOf(2))
            assertArrayEquals(profile.privateKey(), store().load(id)?.privateKey())
            Files.write(backup, byteArrayOf(3))
            assertThrows(IllegalArgumentException::class.java) { store().load(id) }

            val noKey = HostProfileStore(profileDir, { null }, { error("removal does not create encryption keys") })
            removal(this, profiles = noKey).removeConfirmed(id)
            assertNull(noKey.load(id))
            assertFalse(Files.exists(staging))
            assertFalse(Files.exists(backup))
            assertFalse(Files.exists(record))
        }

    @Test
    fun `invalid marker hides only its UUID and does not authorize purge`() =
        runBlocking {
            store().save(id, profile)
            store().save(other, profile)
            draft(id).toFile().writeText("keep until resolved")
            Files.write(marker, byteArrayOf(1))

            assertUnavailable()
            val removal = removal(this, stop = { error("invalid intent must not authorize cleanup") })
            assertEquals(listOf(id), removal.pendingIds())
            assertInterrupted { removal.resume(id) }
            assertTrue(Files.exists(record))
            assertEquals("keep until resolved", draft(id).toFile().readText())
        }

    @Test
    fun `unexpected staging path keeps marker and records until retry can finish`() =
        runBlocking {
            store().save(id, profile)
            val staging = Files.createDirectory(profileDir.resolve("$id.new"))
            assertInterrupted { removal(this).removeConfirmed(id) }
            assertNull(store().load(id))
            assertTrue(Files.isDirectory(staging))
            assertTrue(Files.exists(record))
            assertEquals(listOf(id), removal(this).pendingIds())

            Files.delete(staging)
            removal(this).resume(id)
            assertEquals(emptyList<UUID>(), removal(this).pendingIds())
            assertFalse(Files.exists(record))
        }

    private fun store() = HostProfileStore(profileDir, { key }, { key })

    private fun draft(id: UUID) = root.resolve("$id.draft")

    private fun assertUnavailable() {
        val reopened = store()
        assertEquals(listOf(other), reopened.ids())
        assertNull(reopened.load(id))
        assertThrows(IllegalStateException::class.java) { reopened.save(id, profile) }
        assertThrows(IllegalStateException::class.java) { reopened.delete(id) }
        assertArrayEquals(profile.privateKey(), reopened.load(other)?.privateKey())
    }

    private suspend fun assertInterrupted(block: suspend () -> Unit) {
        try {
            block()
            error("expected cleanup to be interrupted")
        } catch (_: IOException) {
        }
    }

    private fun removal(
        scope: CoroutineScope,
        profiles: HostProfileStore = store(),
        stop: suspend (UUID) -> Unit = {},
        afterPurge: () -> Unit = {},
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): HostRemoval {
        val owners =
            DraftOwners(scope, Dispatchers.IO) { host ->
                object : DraftPersistence by InMemoryDraftPersistence() {
                    override fun clearAll() {
                        Files.deleteIfExists(draft(UUID.fromString(host.value)))
                        afterPurge()
                    }
                }
            }
        return HostRemoval(profiles.removalRecords(), { id -> owners.removeHost(HostProfileId(id.toString())) }, stop, dispatcher)
    }
}
