package jp.ydog.kelpi.hoststorage

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.herdr.kt.transport.ssh.UnknownHostKeyPolicy
import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialProvider
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshExec
import jp.ydog.kelpi.keys.SshKey
import jp.ydog.kelpi.transport.HostTrustFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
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
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

class SavedHostSshTest {
    @get:Rule
    val root = TemporaryFolder()

    @Test
    fun `saved host opener loads the requested id for each fixed command`() =
        runBlocking {
            val id = UUID.randomUUID()
            val commands = mutableListOf<List<String>>()
            val ssh =
                SavedHostSsh(root.root.toPath(), { loaded ->
                    assertEquals(id, loaded)
                    profile()
                }, localResolver()) { config, _, _, _ ->
                    commands += config.remoteCommand
                    TestTransport()
                }
            val open = savedHostOpener(ssh)
            open(id, jp.ydog.kelpi.session.ForegroundConnection.Command.CORE).close()
            open(
                id,
                jp.ydog.kelpi.session.ForegroundConnection.Command
                    .VerifyPiSocketPath(42),
            ).close()
            assertEquals(listOf("hc", "connect"), commands[0])
            assertEquals(listOf("sh", "-c"), commands[1].take(2))
            assertEquals(listOf("kelpi-verify-pi-socket", "42"), commands[1].takeLast(2))
            assertEquals(2, commands.size)
        }

    @Test
    fun `Pi management approval must match the current saved account and pin before DNS`() =
        runBlocking {
            val id = UUID.randomUUID()
            val target = profile()
            val ssh =
                SavedHostSsh(root.root.toPath(), { loaded ->
                    assertEquals(id, loaded)
                    target
                }, HostResolver { error("unexpected resolution") })
            val permission = PiManagementPermission(id, target.host, target.port, target.username, "old pin", "/home/user/extensions")
            val failure = runCatching { ssh.openForPiManagement(permission, listOf("fixed")) }.exceptionOrNull()
            assertTrue(failure is PiManagementNotAuthorized)
        }

    @Test
    fun `saved host opener preserves non trust failures`() =
        runBlocking {
            val ssh = SavedHostSsh(root.root.toPath(), { null }, localResolver())
            assertFailure(SavedHostOpenException.Reason.PROFILE_MISSING) {
                savedHostOpener(ssh)(UUID.randomUUID(), jp.ydog.kelpi.session.ForegroundConnection.Command.CORE)
            }
        }

    @Test
    fun `passes resolved addresses without changing the single saved endpoint or pin`() =
        runBlocking {
            val id = UUID.randomUUID()
            val transport = TestTransport()
            val addresses = listOf(loopback, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2)))
            var reads = 0
            val resolver =
                HostResolver { host ->
                    assertEquals("Saved-HOST.invalid", host)
                    addresses
                }
            val ssh =
                SavedHostSsh(root.root.toPath(), { loaded ->
                    assertEquals(id, loaded)
                    check(++reads == 1)
                    profile()
                }, resolver) { config, resolved, _, _ ->
                    assertEquals(addresses, resolved)
                    assertEquals("Saved-HOST.invalid", config.host)
                    assertEquals(2222, config.port)
                    assertEquals("user", config.user)
                    assertEquals(command, config.remoteCommand)
                    assertEquals(UnknownHostKeyPolicy.REJECT, config.hostKeys.unknownKeyPolicy)
                    val keys = config.hostKeys.store
                    assertEquals(listOf(SshHostKey.fromBlob(hostKey)), keys.keys("Saved-HOST.invalid", 2222))
                    assertTrue(keys.keys("Saved-HOST.invalid", 22).isEmpty())
                    assertTrue(keys.keys(checkNotNull(loopback.hostAddress), 2222).isEmpty())
                    transport
                }

            assertSame(transport, ssh.open(id, command))
            assertFalse(transport.closed)
            assertDirectoryEmpty(root.root.toPath())
        }

    @Test
    fun `socket open uses saved endpoint pin path and credential lease`() =
        runBlocking {
            val id = UUID.randomUUID()
            val transport = TestTransport()
            val ssh =
                SavedHostSsh(
                    root.root.toPath(),
                    { loaded ->
                        assertEquals(id, loaded)
                        profile()
                    },
                    localResolver(),
                    connectSocket = { config, addresses, timeout, _ ->
                        assertEquals("/run/user/1000/pi.sock", config.socketPath)
                        assertEquals("Saved-HOST.invalid", config.host)
                        assertEquals(2222, config.port)
                        assertEquals("user", config.user)
                        assertEquals(listOf(loopback), addresses)
                        assertTrue(timeout.millis > 0)
                        assertEquals(UnknownHostKeyPolicy.REJECT, config.hostKeys.unknownKeyPolicy)
                        assertEquals(listOf(SshHostKey.fromBlob(hostKey)), config.hostKeys.store.keys(config.host, config.port))
                        transport
                    },
                )
            assertSame(transport, ssh.openSocket(id, "/run/user/1000/pi.sock"))
            assertDirectoryEmpty(root.root.toPath())
        }

    @Test
    fun `socket open rejects invalid paths and maps pin failures`() =
        runBlocking {
            var called = false
            val ssh =
                SavedHostSsh(root.root.toPath(), { profile() }, localResolver(), connectSocket = { _, _, _, _ ->
                    called = true
                    throw SshTransportException.HostKeyRejected(
                        MARKER,
                        2222,
                        MARKER,
                        SshTransportException.HostKeyRejected.Reason.CHANGED,
                        IllegalStateException(MARKER),
                    )
                })
            for (path in listOf("relative.sock", "/bad\u0000path")) {
                assertTrue(runCatching { ssh.openSocket(UUID.randomUUID(), path) }.exceptionOrNull() is IllegalArgumentException)
                assertFalse(called)
            }
            assertFailure(SavedHostOpenException.Reason.HOST_KEY_CHANGED) { ssh.openSocket(UUID.randomUUID(), "/valid.sock") }
            assertTrue(called)
        }

    @Test
    fun `a failed open revokes unused credentials retained by the connector`() =
        runBlocking {
            val directory = root.root.toPath()
            lateinit var provider: SshCredentialProvider
            val ssh =
                SavedHostSsh(directory, { profile() }, localResolver()) { _, _, _, credentials ->
                    provider = credentials
                    error(MARKER)
                }

            assertFailure(SavedHostOpenException.Reason.CONNECTION_FAILED) { ssh.open(UUID.randomUUID(), command) }
            assertCredentialsSpent(provider)
            assertDirectoryEmpty(directory)
        }

    @Test
    fun `stages a fresh decryptable encrypted key and releases it even if identity loading fails`() {
        val directory = root.root.toPath()
        val stale = directory.resolve("key-6d36c62b-a07d-4483-9888-781622413de5.pem")
        val unrelated = directory.resolve("notes.pem")
        val link = directory.resolve("key-6d36c62b-a07d-4483-9888-781622413de6.pem")
        Files.createFile(stale)
        Files.createFile(unrelated)
        Files.createSymbolicLink(link, unrelated)
        val records = mutableListOf<Pair<Path, ByteArray>>()
        val snapshots = mutableListOf<ByteArray>()
        val loadFailure = IllegalStateException(MARKER)
        try {
            repeat(2) { index ->
                val pem = clientKey.privateKeyPem()
                val result =
                    runCatching {
                        EncryptedSshKey.acquire(directory, { pem }, {}).use { key ->
                            val credentials = key.credentials
                            val file = credentials.privateKeyPaths.single()
                            val secret = checkNotNull(credentials.passphrase).invoke()
                            assertArrayEquals(ByteArray(pem.size), pem)
                            assertEquals(directory, file.parent)
                            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(file))
                            assertEquals("-----BEGIN ENCRYPTED PRIVATE KEY-----", Files.readAllLines(file).first())
                            assertEquals(clientKey.authorizedKey.split(' ')[1], loadWithPinnedJsch(file, secret))
                            assertTrue(runCatching { loadWithPinnedJsch(file, ByteArray(64) { 48 }) }.isFailure)
                            records += file to secret
                            snapshots += secret.copyOf()
                            if (index == 1) throw loadFailure
                        }
                    }
                if (index == 0) result.getOrThrow() else assertSame(loadFailure, result.exceptionOrNull())
                val (file, secret) = records.last()
                assertFalse(Files.exists(file, NOFOLLOW_LINKS))
                assertArrayEquals(ByteArray(secret.size), secret)
            }
            assertFalse(Files.exists(stale, NOFOLLOW_LINKS))
            assertTrue(Files.exists(unrelated))
            assertTrue(Files.isSymbolicLink(link))
            assertNotEquals(records[0].first, records[1].first)
            assertFalse(snapshots[0].contentEquals(snapshots[1]))
        } finally {
            snapshots.forEach { it.fill(0) }
        }
    }

    @Test
    fun `failed deletion cannot expose a staging path through cancellation`() {
        val cancelled = CancellationException("cancelled")
        lateinit var secret: ByteArray
        val failure =
            runCatching {
                EncryptedSshKey.acquire(root.root.toPath(), clientKey::privateKeyPem, {}).use { key ->
                    val credentials = key.credentials
                    val file = credentials.privateKeyPaths.single()
                    secret = checkNotNull(credentials.passphrase).invoke()
                    Files.delete(file)
                    Files.createDirectory(file)
                    Files.createFile(file.resolve(MARKER))
                    throw cancelled
                }
            }.exceptionOrNull()
        assertSame(cancelled, failure)
        assertTrue(cancelled.suppressed.isEmpty())
        assertArrayEquals(ByteArray(secret.size), secret)
    }

    @Test
    fun `rejects missing and malformed snapshots without trying DNS or SSH`() =
        runBlocking {
            val directory = root.root.toPath()
            val truncatedPin = hostKey.copyOf(19)
            val cases =
                listOf(
                    null to SavedHostOpenException.Reason.PROFILE_MISSING,
                    profile(host = "[example.org]:2222") to SavedHostOpenException.Reason.PROFILE_INVALID,
                    profile(user = "user@somewhere") to SavedHostOpenException.Reason.PROFILE_INVALID,
                    profile(pin = truncatedPin) to SavedHostOpenException.Reason.PROFILE_INVALID,
                )
            val resolver = HostResolver { throw AssertionError("Must not resolve") }
            for ((profile, reason) in cases) {
                val ssh = SavedHostSsh(directory, { profile }, resolver) { _, _, _, _ -> throw AssertionError("Must not connect") }
                assertFailure(reason) { ssh.open(UUID.randomUUID(), command) }
            }
            val unreadable = SavedHostSsh(directory, { error(MARKER) }, resolver)
            assertFailure(SavedHostOpenException.Reason.PROFILE_INVALID) { unreadable.open(UUID.randomUUID(), command) }
            assertDirectoryEmpty(directory)
        }

    @Test
    fun `reports failed SDK credential staging without exposing its details`() =
        runBlocking {
            val directory = root.root.toPath()
            ServerSocket(0, 1, loopback).use { server ->
                val ssh =
                    SavedHostSsh(directory, { profile(port = server.localPort, pem = MARKER.encodeToByteArray()) }, localResolver())
                assertFailure(SavedHostOpenException.Reason.CREDENTIAL_UNAVAILABLE) { ssh.open(UUID.randomUUID(), command) }
            }
            assertDirectoryEmpty(directory)
        }

    @Test
    fun `rejects unknown and changed host keys without exposing SDK diagnostics`() =
        runBlocking {
            for (reason in SshTransportException.HostKeyRejected.Reason.entries) {
                val ssh =
                    SavedHostSsh(root.root.toPath(), { profile() }, localResolver()) { _, _, _, _ ->
                        throw SshTransportException.HostKeyRejected(MARKER, 2222, MARKER, reason, IllegalStateException(MARKER))
                    }
                val savedReason =
                    when (reason) {
                        SshTransportException.HostKeyRejected.Reason.UNKNOWN -> SavedHostOpenException.Reason.HOST_KEY_UNKNOWN
                        SshTransportException.HostKeyRejected.Reason.CHANGED -> SavedHostOpenException.Reason.HOST_KEY_CHANGED
                    }
                assertFailure(savedReason) { ssh.open(UUID.randomUUID(), command) }
                val expected =
                    when (reason) {
                        SshTransportException.HostKeyRejected.Reason.UNKNOWN -> HostTrustFailure.Reason.UNKNOWN
                        SshTransportException.HostKeyRejected.Reason.CHANGED -> HostTrustFailure.Reason.CHANGED
                    }
                val failure =
                    runCatching { savedHostOpener(ssh)(UUID.randomUUID(), jp.ydog.kelpi.session.ForegroundConnection.Command.CORE) }
                        .exceptionOrNull() as HostTrustFailure
                assertEquals(expected, failure.reason)
                assertNull(failure.cause)
                assertTrue(failure.suppressed.isEmpty())
                assertFalse(failure.toString().contains(MARKER))
            }
        }

    @Test
    fun `DNS failure and deadline expiration are distinct and neither stages a key`() =
        runBlocking {
            val directory = root.root.toPath().resolve("keys")
            val failedLookup = HostResolver { error(MARKER) }
            val failed =
                SavedHostSsh(directory, { profile() }, failedLookup) { _, _, _, _ -> throw AssertionError("Must not connect") }
            assertFailure(SavedHostOpenException.Reason.CONNECTION_FAILED) { failed.open(UUID.randomUUID(), command) }

            val release = CountDownLatch(1)
            val stalledLookup =
                HostResolver {
                    release.await(10, TimeUnit.SECONDS)
                    listOf(loopback)
                }
            try {
                val timed =
                    SavedHostSsh(directory, { profile() }, stalledLookup, timeoutMillis = 250) { _, _, _, _ ->
                        throw AssertionError("Must not connect")
                    }
                withTimeout(5_000) {
                    assertFailure(SavedHostOpenException.Reason.OPEN_TIMEOUT) { timed.open(UUID.randomUUID(), command) }
                }
                assertFalse(Files.exists(directory))
            } finally {
                release.countDown()
            }
        }

    @Test
    fun `DNS consumes part of the SDK budget and a stalled handshake releases the key`() =
        runBlocking {
            val directory = root.root.toPath()
            ServerSocket(0, 1, loopback).use { server ->
                server.soTimeout = 5_000
                val resolver =
                    HostResolver {
                        Thread.sleep(200)
                        listOf(loopback)
                    }
                val timeout = 3_000
                val load = { _: UUID -> profile(port = server.localPort) }
                val ssh =
                    SavedHostSsh(directory, load, resolver, timeout) { config, addresses, remaining, provider ->
                        assertTrue(remaining.millis <= timeout - 200)
                        openResolvedSshExec(config, addresses, remaining, provider)
                    }
                val open = async { assertFailure(SavedHostOpenException.Reason.OPEN_TIMEOUT) { ssh.open(UUID.randomUUID(), command) } }
                async(Dispatchers.IO) {
                    server.accept().use {
                        assertDirectoryEmpty(directory)
                        withTimeout(5_000) { open.await() }
                    }
                }.await()
            }
        }

    @Test
    fun `caller cancellation completes without joining the stalled acquisition`() =
        runBlocking {
            val directory = root.root.toPath()
            val ready = CompletableDeferred<Path>()
            val release = CountDownLatch(1)
            val outcome = CompletableDeferred<Throwable?>()
            lateinit var retainedProvider: SshCredentialProvider
            val ssh =
                SavedHostSsh(directory, { profile() }, localResolver()) { config, addresses, remaining, provider ->
                    retainedProvider = provider
                    openResolvedSshExec(config, addresses, remaining) {
                        val lease = provider.acquire()
                        ready.complete((lease.credentials as SshCredentials.KeyFiles).privateKeyPaths.single())
                        release.await(10, TimeUnit.SECONDS)
                        lease
                    }
                }
            val open = async { outcome.complete(runCatching { ssh.open(UUID.randomUUID(), command) }.exceptionOrNull()) }
            try {
                val file = withTimeout(5_000) { ready.await() }
                withTimeout(1_000) { open.cancelAndJoin() }
                assertTrue(withTimeout(1_000) { outcome.await() } is CancellationException)
                assertCredentialsSpent(retainedProvider)
                assertTrue(Files.exists(file))
                release.countDown()
                withTimeout(5_000) {
                    while (Files.exists(file)) delay(10)
                }
                assertDirectoryEmpty(directory)
            } finally {
                release.countDown()
                open.cancel()
            }
        }

    @Test
    fun `a parent deadline remains cancellation rather than an SSH timeout`() =
        runBlocking {
            val release = CountDownLatch(1)
            val resolver =
                HostResolver {
                    release.await(10, TimeUnit.SECONDS)
                    listOf(loopback)
                }
            try {
                val ssh = SavedHostSsh(root.root.toPath(), { profile() }, resolver)
                val failure = runCatching { withTimeout(200) { ssh.open(UUID.randomUUID(), command) } }.exceptionOrNull()
                assertTrue(failure is TimeoutCancellationException)
            } finally {
                release.countDown()
            }
        }

    @Test
    fun `cancellation at the profile dispatcher handoff cannot start a connection`() =
        runBlocking {
            val handoff = Channel<Runnable>(1)
            val releaseProfile = CountDownLatch(1)
            val dispatcher =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (handoff.trySend(block).isFailure) Dispatchers.Default.dispatch(context, block)
                    }
                }
            val resolver = HostResolver { throw AssertionError("Must not resolve") }
            val ssh =
                SavedHostSsh(root.root.toPath(), {
                    check(releaseProfile.await(10, TimeUnit.SECONDS))
                    profile()
                }, resolver) { _, _, _, _ ->
                    throw AssertionError("Must not connect")
                }
            val open = async(dispatcher, start = CoroutineStart.UNDISPATCHED) { ssh.open(UUID.randomUUID(), command) }
            try {
                releaseProfile.countDown()
                val deliver = withTimeout(5_000) { handoff.receive() }
                handoff.close()
                open.cancel()
                deliver.run()
                withTimeout(1_000) { open.join() }
                assertTrue(open.isCancelled)
                assertDirectoryEmpty(root.root.toPath())
            } finally {
                releaseProfile.countDown()
                open.cancel()
                handoff.close()
                handoff.tryReceive().getOrNull()?.run()
            }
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

    private fun assertCredentialsSpent(provider: SshCredentialProvider) {
        val failure = runCatching { provider.acquire() }.exceptionOrNull()
        assertTrue("Expected spent credentials, got $failure", failure is IllegalStateException)
    }

    private fun assertDirectoryEmpty(directory: Path) {
        assertEquals(0L, Files.list(directory).use { it.count() })
    }

    private fun localResolver() = HostResolver { listOf(loopback) }

    private fun profile(
        host: String = "Saved-HOST.invalid",
        port: Int = 2222,
        user: String = "user",
        pin: ByteArray = hostKey,
        pem: ByteArray = clientKey.privateKeyPem(),
    ) = HostProfile(host, port, user, pin, pem)

    private fun loadWithPinnedJsch(
        file: Path,
        secret: ByteArray,
    ): String {
        // JSch is runtime-only on the app classpath.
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
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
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
