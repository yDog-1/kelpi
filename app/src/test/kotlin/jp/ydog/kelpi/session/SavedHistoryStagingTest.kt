package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.history.HistoryReader
import jp.ydog.kelpi.hoststorage.savedHostExecArguments
import jp.ydog.kelpi.session.ForegroundConnection.Command
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

class SavedHistoryStagingTest {
    @Test
    fun `only explicit authorization stages the selected immutable snapshot and cleans only its receipt`() =
        withFixture { host ->
            val other = LocalHost(Files.createDirectory(host.home.resolve("other-host")), host.scope)
            val replaced = LocalHost(host.home, host.scope, host.id)
            val firstRoot = host.root("first", "needle")
            val secondRoot = host.root("second", "second")
            val otherRoot = other.root("first", "remote")
            val first = host.prepare(firstRoot)
            val second = host.prepare(secondRoot)
            val remote = other.prepare(otherRoot)
            assertEquals(first.file.name, remote.file.name)
            assertEquals(first.file.name, second.file.name)
            assertEquals(
                1,
                host.history
                    .search(firstRoot, "needle")
                    .hits.size,
            )
            assertTrue(host.commands.all { it is Command.SavedHistory })
            assertFalse(Files.exists(host.scratch))
            assertFalse(Files.exists(other.scratch))

            val unlisted = SavedHistoryFile(first.file.name, first.file.revision)
            assertThrows(IllegalArgumentException::class.java) { host.staging.authorize(firstRoot, unlisted) }
            assertThrows(IllegalArgumentException::class.java) { host.staging.authorize(secondRoot, first.file) }
            val authorization = host.staging.authorize(firstRoot, first.file)
            assertEquals(StagingResult.Refused, host.staging.stage(authorization, second))
            assertEquals(StagingResult.Refused, host.staging.stage(authorization, remote))
            assertEquals(StagingResult.Refused, other.staging.stage(authorization, first))
            assertEquals(StagingResult.Refused, replaced.staging.stage(authorization, first))
            assertFalse(Files.exists(host.scratch))

            val source = host.home.resolve("first/same.jsonl")
            val originalPrepared = first.copyBytes()
            first.copyBytes().fill(0)
            Files.write(source, transcript("changed by owner"))
            val current = host.prepare(firstRoot)
            assertEquals(StagingResult.Refused, host.staging.stage(authorization, current))
            val firstReceipt = host.stage(authorization, first)
            val secondReceipt = host.stage(host.staging.authorize(secondRoot, second.file), second)
            val input = host.home.resolve(firstReceipt.privateInputRelativeToHome)
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(input)))
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(input.parent)))
            assertArrayEquals(originalPrepared, Files.readAllBytes(input))
            assertArrayEquals(current.copyBytes(), Files.readAllBytes(source))
            assertArrayEquals(second.copyBytes(), Files.readAllBytes(host.home.resolve("second/same.jsonl")))
            assertArrayEquals(remote.copyBytes(), Files.readAllBytes(other.home.resolve("first/same.jsonl")))
            assertEquals(StagingResult.Refused, host.staging.stage(authorization, first))
            assertEquals(StagingResult.Refused, other.staging.cleanup(firstReceipt))
            assertEquals(StagingResult.Refused, replaced.staging.cleanup(firstReceipt))
            assertEquals(StagingResult.Confirmed(Unit), host.staging.cleanup(firstReceipt))
            assertFalse(Files.exists(input.parent))
            assertTrue(Files.exists(host.home.resolve(secondReceipt.privateInputRelativeToHome)))
            assertEquals(StagingResult.Confirmed(Unit), host.staging.cleanup(secondReceipt))
        }

    @Test
    fun `unsafe reservation and changed cleanup identity refuse without touching unrelated files`() =
        withFixture { host ->
            val root = host.root("source", "saved")
            val prepared = host.prepare(root)
            val source = host.home.resolve("source/same.jsonl")

            suspend fun stageWithFreshAuthorization() = host.staging.stage(host.staging.authorize(root, prepared.file), prepared)

            Files.createSymbolicLink(host.scratch, source.parent)
            assertEquals(StagingResult.Refused, stageWithFreshAuthorization())
            Files.delete(host.scratch)
            Files.createDirectory(host.scratch, mode("rwx------"))
            Files.setPosixFilePermissions(host.scratch, PosixFilePermissions.fromString("rwxr-xr-x"))
            assertEquals(StagingResult.Refused, stageWithFreshAuthorization())
            Files.setPosixFilePermissions(host.scratch, PosixFilePermissions.fromString("rwx------"))

            val collision = host.staging.authorize(root, prepared.file)
            val attempt = host.scratch.resolve(collision.locator.attempt.toString())
            Files.createSymbolicLink(attempt, source.parent)
            assertEquals(StagingResult.Refused, host.staging.stage(collision, prepared))
            assertTrue(Files.isSymbolicLink(attempt))

            val modified = host.stage(host.staging.authorize(root, prepared.file), prepared)
            val modifiedFile = host.home.resolve(modified.privateInputRelativeToHome)
            Files.setPosixFilePermissions(modifiedFile, PosixFilePermissions.fromString("rw-r--r--"))
            assertEquals(StagingResult.Refused, host.staging.cleanup(modified))
            assertTrue(Files.exists(modifiedFile))

            val hardlinked = host.stage(host.staging.authorize(root, prepared.file), prepared)
            val linkedFile = host.home.resolve(hardlinked.privateInputRelativeToHome)
            val extraLink = Files.createLink(host.home.resolve("extra-link"), linkedFile)
            assertEquals(StagingResult.Refused, host.staging.cleanup(hardlinked))
            assertTrue(Files.isSameFile(extraLink, linkedFile))

            val swapped = host.stage(host.staging.authorize(root, prepared.file), prepared)
            val swappedFile = host.home.resolve(swapped.privateInputRelativeToHome)
            Files.delete(swappedFile)
            Files.createSymbolicLink(swappedFile, source)
            assertEquals(StagingResult.Refused, host.staging.cleanup(swapped))
            assertTrue(Files.isSymbolicLink(swappedFile))

            val nonempty = host.stage(host.staging.authorize(root, prepared.file), prepared)
            val stillThere = host.home.resolve(nonempty.privateInputRelativeToHome)
            Files.createFile(stillThere.resolveSibling("extra"))
            assertEquals(StagingResult.Refused, host.staging.cleanup(nonempty))
            assertTrue(Files.exists(stillThere))
            assertArrayEquals(prepared.copyBytes(), Files.readAllBytes(source))
        }

    @Test
    fun `transfer corruption interruption unexpected destination and lost replies do not produce receipts or trigger retries`() =
        withFixture { host ->
            val root = host.root("source", "saved")
            val prepared = host.prepare(root)

            suspend fun stage(wire: Wire): Pair<SavedHistoryStaging.Authorization, StagingResult<SavedHistoryStaging.Receipt>> {
                host.wire = wire
                val authorization = host.staging.authorize(root, prepared.file)
                return authorization to host.staging.stage(authorization, prepared)
            }

            assertThrows(IllegalArgumentException::class.java) {
                savedHostExecArguments(Command.Continuation.Stage(UUID.randomUUID(), HistoryReader.MAX_FILE_BYTES + 1))
            }
            val oversized = host.root("oversized", "start")
            Files.write(host.home.resolve("oversized/same.jsonl"), ByteArray(HistoryReader.MAX_FILE_BYTES + 1))
            val oversizedFile = checkNotNull(host.history.list(oversized)).single()
            assertThrows(IllegalArgumentException::class.java) { host.staging.authorize(oversized, oversizedFile) }
            assertEquals(StagingResult.Refused, stage(Wire.CORRUPTED).second)
            assertEquals(StagingResult.Refused, stage(Wire.SHORT).second)
            val (interrupted, dropped) = stage(Wire.DROPPED)
            assertEquals(StagingResult.Unknown(interrupted.locator), dropped)
            assertFalse(Files.exists(host.scratch))

            for (wire in listOf(Wire.WRONG_DESTINATION, Wire.NO_ACK, Wire.REPLACED_BEFORE_ACK)) {
                val (authorization, result) = stage(wire)
                assertEquals(StagingResult.Unknown(authorization.locator), result)
                val leftover = host.scratch.resolve(authorization.locator.attempt.toString()).resolve("input.jsonl")
                assertArrayEquals(prepared.copyBytes(), Files.readAllBytes(leftover))
                host.ready = true
            }
            host.wire = Wire.NORMAL
            val stale = host.staging.authorize(root, prepared.file)
            host.ready = false
            assertEquals(StagingResult.Refused, host.staging.stage(stale, prepared))
            host.ready = true
            val receipt = host.stage(host.staging.authorize(root, prepared.file), prepared)
            host.wire = Wire.NO_ACK
            assertEquals(StagingResult.Unknown(receipt.locator), host.staging.cleanup(receipt))
            assertFalse(Files.exists(host.home.resolve(receipt.privateInputRelativeToHome)))
            assertEquals(7, host.commands.count { it is Command.Continuation.Stage })
            assertEquals(1, host.commands.count { it is Command.Continuation.Cleanup })
        }

    @Test
    fun `revoking the ready lease cancels and closes the channel with the last write in flight`() =
        withFixture { host ->
            val root = host.root("source", "saved")
            val prepared = host.prepare(root)
            val writeStarted = CompletableDeferred<Unit>()
            val writeClosed = CompletableDeferred<Unit>()
            val staging =
                host.history.continuation(host.scope) { command ->
                    val channel = host.open(command, Wire.NORMAL)
                    object : ByteStreamTransport by channel {
                        override suspend fun write(
                            source: ByteArray,
                            offset: Int,
                            length: Int,
                        ): Int {
                            if (source.size == prepared.file.sizeBytes?.toInt()) {
                                writeStarted.complete(Unit)
                                awaitCancellation()
                            }
                            return channel.write(source, offset, length)
                        }

                        override fun close() {
                            channel.close()
                            writeClosed.complete(Unit)
                        }
                    }
                }
            val authorization = staging.authorize(root, prepared.file)
            kotlinx.coroutines.coroutineScope {
                val result = async { staging.stage(authorization, prepared) }
                withTimeout(5_000) {
                    writeStarted.await()
                    checkNotNull(host.scope.coroutineContext[Job]).cancelAndJoin()
                    assertTrue(writeClosed.isCompleted)
                    assertEquals(StagingResult.Unknown(authorization.locator), result.await())
                }
            }
            assertFalse(Files.exists(host.scratch))
        }

    private fun withFixture(test: suspend (LocalHost) -> Unit) {
        assumeTrue(System.getProperty("os.name") == "Linux")
        assumeTrue(runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val home = Files.createTempDirectory(Path.of(System.getProperty("user.home")), ".kelpi-stage-fixture-").toRealPath()
        try {
            runBlocking {
                val lease = SupervisorJob(coroutineContext[Job])
                try {
                    test(LocalHost(home, CoroutineScope(coroutineContext + lease)))
                } finally {
                    lease.cancelAndJoin()
                }
            }
        } finally {
            home.toFile().deleteRecursively()
        }
    }

    private class LocalHost(
        val home: Path,
        val scope: CoroutineScope,
        val id: UUID = UUID.randomUUID(),
    ) {
        val scratch = home.resolve(CONTINUATION_SCRATCH)
        val commands = mutableListOf<Command>()
        var ready = true
        var wire = Wire.NORMAL
        val history =
            SavedPiHistory(
                id,
                checkConnection = { if (!ready) throw CancellationException() },
                exitedSuccessfully = {
                    val channel = it as ProcessChannel
                    val success = runInterruptible(Dispatchers.IO) { channel.process.waitFor() == 0 }
                    if (channel.wire == Wire.REPLACED_BEFORE_ACK) ready = false
                    success
                },
            ) { open(it, Wire.NORMAL) }
        val staging = history.continuation(scope) { open(it, wire) }

        fun root(
            name: String,
            text: String,
        ): SavedHistoryRoot {
            val directory = Files.createDirectory(home.resolve(name))
            Files.write(directory.resolve("same.jsonl"), transcript(text))
            return checkNotNull(SavedHistoryRoot.parse(name))
        }

        suspend fun prepare(root: SavedHistoryRoot): PreparedSavedHistory {
            val file = checkNotNull(history.list(root)).single()
            return checkNotNull(history.prepareContinuation(root, file))
        }

        suspend fun stage(
            authorization: SavedHistoryStaging.Authorization,
            prepared: PreparedSavedHistory,
        ): SavedHistoryStaging.Receipt = (staging.stage(authorization, prepared) as StagingResult.Confirmed).value

        fun open(
            command: Command,
            wire: Wire,
        ): ProcessChannel {
            commands += command
            val args = savedHostExecArguments(command)
            // Keep the routed program unchanged; supply a synthetic account home without SSH or credentials.
            val fixtureHome =
                "import sys, pwd, types; home = sys.argv.pop(1); pwd.getpwuid = lambda uid: types.SimpleNamespace(pw_dir=home)\n"
            val process = ProcessBuilder(args.take(3) + (fixtureHome + args[3]) + home.toString() + args.drop(4)).start()
            return ProcessChannel(process, wire)
        }
    }

    private enum class Wire { NORMAL, CORRUPTED, SHORT, DROPPED, NO_ACK, WRONG_DESTINATION, REPLACED_BEFORE_ACK }

    private class ProcessChannel(
        val process: Process,
        val wire: Wire,
    ) : ByteStreamTransport {
        private var written = 0
        private var replacedReply = false

        override suspend fun read(
            destination: ByteArray,
            offset: Int,
            length: Int,
        ): Int =
            runInterruptible(Dispatchers.IO) {
                when (wire) {
                    Wire.NO_ACK -> {
                        process.inputStream.readBytes()
                        -1
                    }

                    Wire.WRONG_DESTINATION -> {
                        if (replacedReply) return@runInterruptible -1
                        replacedReply = true
                        val reply = process.inputStream.readBytes().decodeToString()
                        val replaced = reply.replaceBefore(' ', UUID.randomUUID().toString()).encodeToByteArray()
                        replaced.copyInto(destination, offset)
                        replaced.size
                    }

                    else -> {
                        process.inputStream.read(destination, offset, length)
                    }
                }
            }

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int =
            runInterruptible(Dispatchers.IO) {
                val count = minOf(length, 13) // Exercise short writes through the production exchange.
                val chunk = source.copyOfRange(offset, offset + count)
                when {
                    wire == Wire.CORRUPTED && written == 0 -> {
                        chunk[0] = (chunk[0].toInt() xor 1).toByte()
                    }

                    wire == Wire.DROPPED && written >= 32 -> {
                        throw java.io.IOException("Synthetic channel loss")
                    }

                    wire == Wire.SHORT && written >= 32 -> {
                        process.outputStream.close()
                        return@runInterruptible count
                    }
                }
                written += count
                process.outputStream.write(chunk)
                process.outputStream.flush()
                count
            }

        override fun close() {
            process.destroyForcibly()
        }
    }

    private companion object {
        fun mode(value: String) = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(value))

        fun transcript(text: String): ByteArray =
            (
                """{"type":"session","version":3,"id":"same-id"}""" + "\n" +
                    """{"type":"message","id":"a","parentId":null,"message":{"role":"user","content":"$text"}}""" + "\n"
            ).encodeToByteArray()
    }
}
