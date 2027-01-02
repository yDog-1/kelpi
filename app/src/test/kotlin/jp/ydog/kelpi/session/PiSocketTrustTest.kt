package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.session.ForegroundConnection.Command
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.ProtocolFamily
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

class PiSocketTrustTest {
    @Test
    fun `checks the filesystem again before every new streamlocal channel`() =
        withEndpoint {
            Files.delete(dir)
            assertAbsent()
            Files.createDirectory(dir, PosixFilePermissions.asFileAttribute(privateDir))
            assertAbsent()
            withSocket {
                val forward = checkPath()
                assertEquals(listOf(Command.PiSocket(socket.toString())), forward)
            }
            Files.delete(socket)
            assertAbsent()
        }

    @Test
    fun `rejects group writable ancestors and nonprivate directory or socket modes`() =
        withEndpoint {
            withSocket {
                for ((path, mode) in listOf(parent to "rwxrwx---", dir to "rwxr-x---", socket to "rw-rw----")) {
                    val original = Files.getPosixFilePermissions(path)
                    Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(mode))
                    try {
                        assertBlocked()
                    } finally {
                        Files.setPosixFilePermissions(path, original)
                    }
                }
            }
        }

    @Test
    fun `rejects symlinked ancestors private directory and socket`() =
        withEndpoint {
            withSocket {
                for (path in listOf(parent, dir, socket)) {
                    val real = Files.move(path, path.resolveSibling("real"))
                    Files.createSymbolicLink(path, real)
                    try {
                        assertBlocked()
                    } finally {
                        Files.delete(path)
                        Files.move(real, path)
                    }
                }
            }
        }

    @Test
    fun `rejects a private directory reporting another account as owner`() =
        withEndpoint {
            withSocket {
                assertEquals(listOf(Command.PiSocket(socket.toString())), checkPath())
                reportForeignDirectoryOwner()
                assertBlocked()
            }
        }

    @Test
    fun `stat failure on an existing socket is not absence`() =
        withEndpoint {
            withSocket {
                failSocketStat()
                assertBlocked()
            }
        }

    @Test
    fun `failed directory enumeration cannot report absence`() =
        withEndpoint {
            failFind()
            assertBlocked()
        }

    @Test
    fun `absence marker without exit status is unverified`() =
        runBlocking {
            val reply = VerificationReply("absent 42\n".encodeToByteArray())
            val result = runCatching { openVerifiedPiSocket(42) { reply } }
            assertTrue(reply.closed)
            assertFalse("EOF is not a successful verifier exit", result.exceptionOrNull() is PiSocketAbsent)
            assertTrue(result.isFailure)
        }

    @Test
    fun `complete absence marker requires successful exec completion`() =
        runBlocking {
            for (status in listOf(-1, 1, 0)) {
                val reply = VerificationReply("absent 42\n".encodeToByteArray())
                val result =
                    runCatching {
                        openVerifiedPiSocket(42, exitStatus = {
                            assertFalse(reply.closed)
                            status
                        }) { command ->
                            assertEquals(Command.VerifyPiSocketPath(42), command)
                            reply
                        }
                    }
                assertTrue(reply.closed)
                assertTrue(result.isFailure)
                assertEquals(status == 0, result.exceptionOrNull() is PiSocketAbsent)
            }
        }

    @Test
    fun `rejects malformed truncated and overlong verification replies without forwarding`() =
        runBlocking {
            val invalid =
                listOf(
                    "",
                    "absent 42",
                    "absent 43\n",
                    "absent 42\ntrailing",
                    "relative/.kelpi-pi/42.sock\n",
                    "/h/.kelpi-pi/43.sock\n",
                    "/h/.kelpi-pi/42.sock",
                    "x".repeat(108),
                )
            for (output in invalid) {
                val reply = VerificationReply(output.encodeToByteArray())
                val result =
                    runCatching {
                        openVerifiedPiSocket(42) { command ->
                            assertEquals(Command.VerifyPiSocketPath(42), command)
                            reply
                        }
                    }
                assertTrue(result.exceptionOrNull() is IllegalStateException)
                assertTrue(reply.closed)
            }
        }

    private fun withEndpoint(test: Endpoint.() -> Unit) {
        assumeTrue(System.getProperty("os.name") == "Linux")
        val home =
            Path
                .of(System.getProperty("user.home"))
                .toRealPath()
        val root = Files.createTempDirectory(home, ".kp-")
        try {
            val endpoint = Endpoint(root)
            assumeTrue(
                endpoint.socket
                    .toString()
                    .encodeToByteArray()
                    .size <= 107,
            )
            endpoint.test()
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private class Endpoint(
        root: Path,
    ) {
        val parent: Path = Files.createDirectory(root.resolve("parent"))
        private val home: Path = Files.createDirectory(parent.resolve("home"))
        val dir: Path = Files.createDirectory(home.resolve(".kelpi-pi"), PosixFilePermissions.asFileAttribute(privateDir))
        val socket: Path = dir.resolve("42.sock")
        private val bin: Path = Files.createDirectory(root.resolve("bin"))
        private val originalPath = System.getenv("PATH")

        init {
            // Substitute only the NSS record; the verifier runs its real filesystem checks.
            installCommand("getent", "printf 'test:x:%s:0::%s:/bin/sh\\n' \"\$2\" \"\$KELPI_TEST_PASSWD_HOME\"")
        }

        fun reportForeignDirectoryOwner() {
            installCommand(
                "stat",
                $$"""
                PATH="$KELPI_TEST_ORIGINAL_PATH"
                if [ "$4" = "$KELPI_TEST_PASSWD_HOME/.kelpi-pi" ]; then
                    metadata=$(stat "$@")
                    owner=${metadata%% *}
                    printf '%s %s\n' "$((owner + 1))" "${metadata#* }"
                else
                    exec stat "$@"
                fi
                """.trimIndent(),
            )
        }

        fun failSocketStat() {
            installCommand(
                "stat",
                $$"""
                PATH="$KELPI_TEST_ORIGINAL_PATH"
                case "$4" in */42.sock) exit 1 ;; esac
                exec stat "$@"
                """.trimIndent(),
            )
        }

        fun failFind() {
            installCommand("find", "exit 1")
        }

        private fun installCommand(
            name: String,
            script: String,
        ) {
            val file = Files.write(bin.resolve(name), "#!/bin/sh\nset -eu\n$script\n".encodeToByteArray())
            Files.setPosixFilePermissions(file, privateDir)
        }

        fun withSocket(test: () -> Unit) {
            // The unit test JVM has this JDK overload, but the Android API stubs do not.
            val open = ServerSocketChannel::class.java.getMethod("open", ProtocolFamily::class.java)
            (open.invoke(null, StandardProtocolFamily.UNIX) as ServerSocketChannel).use { server ->
                server.bind(UnixDomainSocketAddress.of(socket))
                Files.setPosixFilePermissions(socket, PosixFilePermissions.fromString("rw-------"))
                test()
                server.configureBlocking(false)
                assertNull(server.accept())
            }
        }

        fun assertBlocked() {
            val forwards = checkPath(expectTrusted = false)
            assertEquals(emptyList<Command.PiSocket>(), forwards)
        }

        fun assertAbsent() {
            assertEquals(emptyList<Command.PiSocket>(), checkPath(expectTrusted = false, expectAbsent = true))
        }

        fun checkPath(
            expectTrusted: Boolean = true,
            expectAbsent: Boolean = false,
        ): List<Command.PiSocket> =
            runBlocking {
                val process =
                    ProcessBuilder(piSocketVerificationCommand(42))
                        .apply {
                            val env = environment()
                            env["PATH"] = "$bin:$originalPath"
                            env["KELPI_TEST_ORIGINAL_PATH"] = originalPath
                            env["KELPI_TEST_PASSWD_HOME"] = home.toString()
                            env["HOME"] = bin.toString()
                            env["XDG_RUNTIME_DIR"] = bin.toString()
                        }.start()
                val (output, status) =
                    try {
                        assertTrue(process.waitFor(5, TimeUnit.SECONDS))
                        val exit = process.exitValue()
                        assertEquals(expectTrusted || expectAbsent, exit == 0)
                        process.inputStream.readAllBytes() to exit
                    } finally {
                        if (process.isAlive) process.destroyForcibly()
                    }
                val reply = VerificationReply(output)
                val forwards = mutableListOf<Command.PiSocket>()
                val result =
                    runCatching {
                        openVerifiedPiSocket(42, exitStatus = { status }) { command ->
                            when (command) {
                                Command.CORE -> {
                                    error("Verification requested a Core channel")
                                }

                                is Command.VerifyPiSocketPath -> {
                                    reply
                                }

                                is Command.PiSocket -> {
                                    assertTrue(reply.closed)
                                    forwards += command
                                    VerificationReply(byteArrayOf())
                                }

                                is Command.SavedHistory -> {
                                    error("Unexpected history read")
                                }

                                is Command.Continuation -> {
                                    throw AssertionError("Unexpected staging command")
                                }
                            }
                        }.close()
                    }
                assertTrue(reply.closed)
                if (expectTrusted) {
                    result.getOrThrow()
                } else {
                    assertFalse(result.isSuccess)
                    assertEquals(expectAbsent, result.exceptionOrNull() is PiSocketAbsent)
                }
                forwards
            }
    }

    private class VerificationReply(
        private val bytes: ByteArray,
    ) : ByteStreamTransport {
        private var index = 0
        var closed = false
            private set

        override fun close() {
            closed = true
        }

        override suspend fun read(
            destination: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (index == bytes.size) return -1
            val count = minOf(length, 3, bytes.size - index)
            bytes.copyInto(destination, offset, index, index + count)
            index += count
            return count
        }

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int = error("Verification transport is read-only")
    }

    private companion object {
        val privateDir = PosixFilePermissions.fromString("rwx------")
    }
}
