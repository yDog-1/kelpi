package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.hoststorage.SavedHostSsh
import jp.ydog.kelpi.hoststorage.savedHostOpener
import jp.ydog.kelpi.keys.SshKey
import jp.ydog.kelpi.persistence.DraftController
import jp.ydog.kelpi.persistence.InMemoryDraftPersistence
import jp.ydog.kelpi.session.ForegroundConnection.Command
import jp.ydog.kelpi.session.ForegroundConnection.Phase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit

class SavedHistoryStagingSshTest {
    @Test
    fun `pinned loopback exec delivers stage and cleanup receipts and disconnect closes an in-flight channel`() {
        assumeTrue(System.getenv("KELPI_STAGING_LOOPBACK") == "1")
        check(System.getProperty("os.name") == "Linux")
        val home = Files.createTempDirectory(Path.of(System.getProperty("user.home")), ".kelpi-loopback-").toRealPath()
        try {
            val fixture = home.resolve("fixture.py")
            checkNotNull(javaClass.getResourceAsStream("/continuation-loopback.py")).use { Files.copy(it, fixture) }
            val first = checkNotNull(SavedHistoryRoot.parse("first"))
            val second = checkNotNull(SavedHistoryRoot.parse("second"))
            Files.write(home.resolve("reader.py"), savedPiHistoryCommand(first, null)[3].encodeToByteArray())
            Files.write(home.resolve("continuation.py"), savedHistoryContinuationScript.encodeToByteArray())
            val firstPath = Files.createDirectory(home.resolve(first.path)).resolve("same.jsonl")
            val secondPath = Files.createDirectory(home.resolve(second.path)).resolve("same.jsonl")
            val firstBytes = transcript("first")
            val secondBytes = transcript("second")
            Files.write(firstPath, firstBytes)
            Files.write(secondPath, secondBytes)
            val client = SshKey.generate()
            Files.write(home.resolve("client.pub"), client.authorizedKey.encodeToByteArray())
            val process =
                ProcessBuilder("python3", "-I", fixture.toString(), "serve", home.toString())
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
                    .apply {
                        environment().clear()
                        environment()["PATH"] = checkNotNull(System.getenv("PATH"))
                        environment()["HOME"] = home.toString()
                    }.start()
            try {
                val port =
                    checkNotNull(
                        process.inputStream
                            .bufferedReader()
                            .readLine()
                            ?.toIntOrNull(),
                    ) { "Loopback fixture did not start" }
                val hostId = UUID.randomUUID()
                val key = client.privateKeyPem()
                val profile =
                    try {
                        HostProfile(
                            "127.0.0.1",
                            port,
                            Files.readAllBytes(home.resolve("user")).decodeToString(),
                            Files.readAllBytes(home.resolve("host-pin")),
                            key,
                        )
                    } finally {
                        key.fill(0)
                    }
                val open = savedHostOpener(SavedHostSsh(home.resolve("keystaging"), { id -> profile.takeIf { id == hostId } }))
                runBlocking {
                    withTimeout(40_000) {
                        var holdStage = false
                        val writeStarted = CompletableDeferred<Unit>()
                        val writeClosed = CompletableDeferred<Unit>()
                        val drafts = DraftController(InMemoryDraftPersistence(), this, Dispatchers.Unconfined)
                        val owner =
                            ForegroundConnection(
                                hostId,
                                this,
                                Dispatchers.Default,
                                { drafts },
                                connectionFactory = { guarded -> CoreConnection(null, { guarded(Command.CORE) }, { error("No Pi") }) },
                            ) { id, command ->
                                when (command) {
                                    Command.CORE -> {
                                        CoreReplies()
                                    }

                                    is Command.Continuation.Stage -> {
                                        val channel = open(id, command)
                                        if (!holdStage) channel else holdPayload(channel, command.size, writeStarted, writeClosed)
                                    }

                                    else -> {
                                        open(id, command)
                                    }
                                }
                            }
                        try {
                            owner.connect()
                            val live = (owner.state.first { it.phase is Phase.Ready }.phase as Phase.Ready).live
                            val history = live.savedHistory
                            val staging = live.continuation

                            suspend fun prepare(root: SavedHistoryRoot): PreparedSavedHistory {
                                val file = checkNotNull(history.list(root)).single()
                                return checkNotNull(history.prepareContinuation(root, file))
                            }
                            val a = prepare(first)
                            val b = prepare(second)
                            val changed = transcript("owner edited after preparation")
                            Files.write(firstPath, changed)
                            val one = (staging.stage(staging.authorize(first, a.file), a) as StagingResult.Confirmed).value
                            val two = (staging.stage(staging.authorize(second, b.file), b) as StagingResult.Confirmed).value
                            val inputOne = home.resolve(one.privateInputRelativeToHome)
                            val inputTwo = home.resolve(two.privateInputRelativeToHome)
                            assertArrayEquals(firstBytes, Files.readAllBytes(inputOne))
                            assertArrayEquals(secondBytes, Files.readAllBytes(inputTwo))
                            assertEquals(StagingResult.Confirmed(Unit), staging.cleanup(one))
                            assertFalse(Files.exists(inputOne.parent))
                            assertTrue(Files.exists(inputTwo))
                            assertEquals(StagingResult.Confirmed(Unit), staging.cleanup(two))
                            assertFalse(Files.exists(inputTwo.parent))
                            assertArrayEquals(changed, Files.readAllBytes(firstPath))
                            assertArrayEquals(secondBytes, Files.readAllBytes(secondPath))

                            holdStage = true
                            val authorization = staging.authorize(first, a.file)
                            val outcome = async { staging.stage(authorization, a) }
                            writeStarted.await()
                            owner.disconnect()
                            assertTrue("Disconnect must join the channel close", writeClosed.isCompleted)
                            assertEquals(StagingResult.Unknown(authorization.locator), outcome.await())
                            assertFalse(Files.exists(home.resolve(CONTINUATION_SCRATCH).resolve(authorization.locator.attempt.toString())))
                        } finally {
                            owner.close()
                            drafts.retire()
                        }
                    }
                }
            } finally {
                process.outputStream.close()
                if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
            }
        } finally {
            home.toFile().deleteRecursively()
        }
    }

    private fun holdPayload(
        channel: ByteStreamTransport,
        size: Int,
        writeStarted: CompletableDeferred<Unit>,
        writeClosed: CompletableDeferred<Unit>,
    ): ByteStreamTransport =
        object : ByteStreamTransport by channel {
            override suspend fun write(
                source: ByteArray,
                offset: Int,
                length: Int,
            ): Int {
                if (source.size == size) {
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

    private fun transcript(text: String): ByteArray =
        buildString {
            appendLine("""{"type":"session","version":3,"id":"same-id"}""")
            appendLine("""{"type":"message","id":"a","parentId":null,"message":{"role":"user","content":"$text"}}""")
        }.encodeToByteArray()
}
