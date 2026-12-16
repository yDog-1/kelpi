package jp.ydog.kelpi.hoststorage

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.herdr.kt.transport.ssh.UnknownHostKeyPolicy
import jp.ydog.kelpi.keys.SshKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.UUID
import kotlin.coroutines.CoroutineContext

class SavedHostSshTest {
    @get:Rule
    val root = TemporaryFolder()

    @Test
    fun `passes only the saved endpoint pin and a decryptable encrypted key to the SDK`() =
        runBlocking {
            val directory = root.root.toPath()
            val stale = directory.resolve("key-6d36c62b-a07d-4483-9888-781622413de5.pem")
            val unrelated = directory.resolve("notes.pem")
            val link = directory.resolve("key-6d36c62b-a07d-4483-9888-781622413de6.pem")
            Files.createFile(stale)
            Files.createFile(unrelated)
            Files.createSymbolicLink(link, unrelated)
            val id = UUID.randomUUID()
            val transport = TestTransport()
            val leases = mutableListOf<Pair<Path, ByteArray>>()
            val pastSecrets = mutableListOf<ByteArray>()
            val ssh =
                SavedHostSsh(directory, { loaded ->
                    assertEquals(id, loaded)
                    profile()
                }) { config ->
                    assertEquals("example.org", config.host)
                    assertEquals(2222, config.port)
                    assertEquals("user", config.user)
                    assertEquals(command, config.remoteCommand)
                    assertEquals(UnknownHostKeyPolicy.REJECT, config.hostKeys.unknownKeyPolicy)
                    val keys = config.hostKeys.store
                    assertEquals(listOf(SshHostKey.fromBlob(hostKey)), keys.keys("example.org", 2222))
                    assertTrue(keys.keys("example.org", 22).isEmpty())
                    assertTrue(keys.keys("example.com", 2222).isEmpty())
                    val credentials = config.credentials as SshCredentials.KeyFiles
                    val file = credentials.privateKeyPaths.single()
                    val secret = checkNotNull(credentials.passphrase).invoke()
                    assertEquals(directory, file.parent)
                    assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(file))
                    assertEquals("-----BEGIN ENCRYPTED PRIVATE KEY-----", Files.readAllLines(file).first())
                    assertEquals(clientKey.authorizedKey.split(' ')[1], loadWithPinnedJsch(file, secret))
                    assertTrue(runCatching { loadWithPinnedJsch(file, ByteArray(64) { 48 }) }.isFailure)
                    leases += file to secret
                    pastSecrets += secret.copyOf()
                    transport
                }

            repeat(2) { assertSame(transport, ssh.open(id, command)) }

            assertFalse(transport.closed)
            assertFalse(Files.exists(stale, NOFOLLOW_LINKS))
            assertTrue(Files.exists(unrelated))
            assertTrue(Files.isSymbolicLink(link))
            assertNotEquals(leases[0].first, leases[1].first)
            assertFalse(pastSecrets[0].contentEquals(pastSecrets[1]))
            leases.forEach { (file, secret) ->
                assertFalse(Files.exists(file, NOFOLLOW_LINKS))
                assertArrayEquals(ByteArray(secret.size), secret)
            }
            pastSecrets.forEach { it.fill(0) }
        }

    @Test
    fun `rejects missing and malformed profiles without an SSH attempt`() =
        runBlocking {
            val directory = root.root.toPath()
            val truncatedPin = hostKey.copyOf(19)
            val cases =
                listOf(
                    null to SavedHostOpenException.Reason.PROFILE_MISSING,
                    profile(host = "[example.org]:2222") to SavedHostOpenException.Reason.PROFILE_INVALID,
                    profile(user = "user@somewhere") to SavedHostOpenException.Reason.PROFILE_INVALID,
                    profile(pin = truncatedPin) to SavedHostOpenException.Reason.PROFILE_INVALID,
                    profile(pem = MARKER.encodeToByteArray()) to SavedHostOpenException.Reason.CREDENTIAL_UNAVAILABLE,
                )
            for ((profile, reason) in cases) {
                val ssh = SavedHostSsh(directory, { profile }) { error("Must not connect") }
                assertFailure(reason) { ssh.open(UUID.randomUUID(), command) }
                assertTrue(Files.list(directory).use { it.count() } == 0L)
            }
            val unreadable = SavedHostSsh(directory, { error(MARKER) }) { error("Must not connect") }
            assertFailure(SavedHostOpenException.Reason.PROFILE_INVALID) { unreadable.open(UUID.randomUUID(), command) }
        }

    @Test
    fun `removes the lease and drops diagnostics if the SDK rejects the host`() =
        runBlocking {
            val directory = root.root.toPath()
            val ssh =
                SavedHostSsh(directory, { profile() }) {
                    throw SshTransportException.HostKeyRejected(
                        MARKER,
                        2222,
                        MARKER,
                        SshTransportException.HostKeyRejected.Reason.CHANGED,
                        IllegalStateException(MARKER),
                    )
                }
            assertFailure(SavedHostOpenException.Reason.HOST_KEY_CHANGED) { ssh.open(UUID.randomUUID(), command) }
            assertTrue(Files.list(directory).use { it.count() } == 0L)
        }

    @Test
    fun `cancellation before the worker asks for the credential denies the callback`() =
        runBlocking {
            val directory = root.root.toPath()
            val workerReady = CompletableDeferred<Unit>()
            val releaseWorker = CompletableDeferred<Unit>()
            val callbackFailed = CompletableDeferred<Boolean>()
            val ssh =
                SavedHostSsh(directory, { profile() }) { config ->
                    workerReady.complete(Unit)
                    releaseWorker.await()
                    val callback = checkNotNull((config.credentials as SshCredentials.KeyFiles).passphrase)
                    val result = runCatching { callback() }
                    callbackFailed.complete(result.isFailure)
                    result.getOrThrow()
                    error("Must not connect")
                }
            val open = async { ssh.open(UUID.randomUUID(), command) }
            workerReady.await()
            open.cancel()
            releaseWorker.complete(Unit)
            open.join()
            assertTrue(callbackFailed.await())
            assertTrue(Files.list(directory).use { it.count() } == 0L)
        }

    @Test
    fun `cancellation after the callback leaves the worker lease intact until the result is reclaimed`() =
        runBlocking {
            val directory = root.root.toPath()
            val workerHasKey = CompletableDeferred<Pair<Path, ByteArray>>()
            val releaseWorker = CompletableDeferred<Unit>()
            val transport = TestTransport()
            val ssh =
                SavedHostSsh(directory, { profile() }) { config ->
                    val credentials = config.credentials as SshCredentials.KeyFiles
                    workerHasKey.complete(credentials.privateKeyPaths.single() to checkNotNull(credentials.passphrase).invoke())
                    releaseWorker.await()
                    transport
                }
            val open = async { ssh.open(UUID.randomUUID(), command) }
            val (file, secret) = workerHasKey.await()
            open.cancel()
            try {
                val second = SavedHostSsh(directory, { profile() }) { TestTransport() }
                second.open(UUID.randomUUID(), command).close()
                assertEquals(clientKey.authorizedKey.split(' ')[1], loadWithPinnedJsch(file, secret))
            } finally {
                releaseWorker.complete(Unit)
            }
            open.join()
            assertTrue(transport.closed)
            assertFalse(Files.exists(file, NOFOLLOW_LINKS))
            assertArrayEquals(ByteArray(secret.size), secret)
        }

    @Test
    fun `cancellation wins over a late connect failure on the IO dispatcher`() =
        runBlocking {
            val directory = root.root.toPath()
            val workerReady = CompletableDeferred<Unit>()
            val releaseWorker = CompletableDeferred<Unit>()
            val outcome = CompletableDeferred<Throwable?>()
            val ssh =
                SavedHostSsh(directory, { profile() }) {
                    workerReady.complete(Unit)
                    releaseWorker.await()
                    error(MARKER)
                }
            val open = async(Dispatchers.IO) { outcome.complete(runCatching { ssh.open(UUID.randomUUID(), command) }.exceptionOrNull()) }
            workerReady.await()
            open.cancel()
            releaseWorker.complete(Unit)
            open.join()
            assertTrue(outcome.await() is CancellationException)
            assertTrue(Files.list(directory).use { it.count() } == 0L)
        }

    @Test
    fun `cancellation at dispatcher handoff closes the undelivered transport`() =
        runBlocking {
            val directory = root.root.toPath()
            val handoff = CompletableDeferred<Runnable>()
            val dispatcher =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (!handoff.complete(block)) Dispatchers.Default.dispatch(context, block)
                    }
                }
            val transport = TestTransport()
            val ssh = SavedHostSsh(directory, { profile() }) { transport }
            val open = async(dispatcher, start = CoroutineStart.UNDISPATCHED) { ssh.open(UUID.randomUUID(), command) }
            val deliver = withTimeout(10_000) { handoff.await() }
            open.cancel()
            deliver.run()
            withTimeout(10_000) { open.join() }
            assertTrue(transport.closed)
            assertTrue(Files.list(directory).use { it.count() } == 0L)
        }

    private suspend fun assertFailure(
        reason: SavedHostOpenException.Reason,
        open: suspend () -> ByteStreamTransport,
    ) {
        val failure = runCatching { open() }.exceptionOrNull() as SavedHostOpenException
        assertEquals(reason, failure.reason)
        assertNull(failure.cause)
        assertTrue(failure.suppressed.isEmpty())
        assertFalse(failure.toString().contains(MARKER))
    }

    private fun profile(
        host: String = "example.org",
        user: String = "user",
        pin: ByteArray = hostKey,
        pem: ByteArray = clientKey.privateKeyPem(),
    ) = HostProfile(host, 2222, user, pin, pem)

    private fun loadWithPinnedJsch(
        file: Path,
        secret: ByteArray,
    ): String {
        // The pinned Android SDK's JSch dependency is runtime-only on the app classpath.
        val type = Class.forName("com.jcraft.jsch.JSch")
        val jsch = type.getConstructor().newInstance()
        try {
            type.getMethod("addIdentity", String::class.java, ByteArray::class.java).invoke(jsch, file.toString(), secret)
            val repository = type.getMethod("getIdentityRepository").invoke(jsch)
            val identities = Class.forName("com.jcraft.jsch.IdentityRepository").getMethod("getIdentities").invoke(repository) as List<*>
            val publicKey = Class.forName("com.jcraft.jsch.Identity").getMethod("getPublicKeyBlob").invoke(identities.single()) as ByteArray
            return Base64.getEncoder().encodeToString(publicKey)
        } finally {
            type.getMethod("removeAllIdentity").invoke(jsch)
        }
    }

    private class TestTransport : ByteStreamTransport {
        var closed = false

        override suspend fun read(
            destination: ByteArray,
            offset: Int,
            length: Int,
        ): Int = error("Unexpected read")

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int = error("Unexpected write")

        override fun close() {
            closed = true
        }
    }

    private companion object {
        val clientKey by lazy { SshKey.generate() }
        val hostKey =
            ByteBuffer
                .allocate(51)
                .putInt(11)
                .put("ssh-ed25519".encodeToByteArray())
                .putInt(32)
                .put(ByteArray(32) { 1 })
                .array()
        val command = listOf("hc", "connect")
        const val MARKER = "private data must not escape"
    }
}
