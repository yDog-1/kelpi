package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.history.HistoryEntry
import jp.ydog.kelpi.history.HistoryPart
import jp.ydog.kelpi.history.HistoryRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.measureTimeMillis

class SavedHistorySearchTest {
    @Test
    fun `real reader searches Japanese and ASCII and selects exact revisions within one root and connection`() =
        withRoots { first, second, otherHost ->
            val filename = "same.jsonl"
            Files.write(first.resolve(filename), fixture("正しい会話 · SearchToken & 日本語の目印"))
            Files.write(second.resolve(filename), fixture("別の会話 · SearchToken"))
            Files.write(otherHost.resolve(filename), fixture("別のホスト · SearchToken"))
            val root = allowed(first)
            val alternate = allowed(second)
            val source = localReader()
            // The second opener simulates a different SSH account with the same relative root and filename.
            val otherSource = localReader(resolve = { allowed(otherHost) })
            runBlocking {
                val japanese = source.search(root, "日本語の目印")
                val hit = japanese.hits.single()
                assertEquals(filename, hit.file.name)
                assertTrue(hit.excerpt.contains("日本語の目印"))
                assertFalse(japanese.partial)
                assertTrue(source.search(alternate, "日本語の目印").hits.isEmpty())
                assertTrue(otherSource.search(root, "日本語の目印").hits.isEmpty())
                assertTrue(source.search(root, "nothing matches this").hits.isEmpty())
                assertEquals(
                    hit.file,
                    source
                        .search(root, "sEaRcHtOkEn")
                        .hits
                        .single()
                        .file,
                )
                assertTrue(
                    source
                        .search(alternate, "searchtoken")
                        .hits
                        .single()
                        .excerpt
                        .contains("別の会話"),
                )
                assertTrue(
                    otherSource
                        .search(root, "searchtoken")
                        .hits
                        .single()
                        .excerpt
                        .contains("別のホスト"),
                )
                val selected = source.load(root, hit.file) as SavedTranscript.RetainedPath
                assertTrue(
                    selected.entries
                        .single()
                        .parts
                        .single()
                        .text
                        .startsWith("正しい会話"),
                )
                assertNull(runCatching { source.load(alternate, hit.file) }.getOrNull())
                assertNull(runCatching { otherSource.load(root, hit.file) }.getOrNull())
                Files.write(first.resolve(filename), fixture("different after search"))
                assertNull(runCatching { source.load(root, hit.file) }.getOrNull())
            }
        }

    @Test
    fun `changed malformed and ambiguous files are counted without guessing a hit`() =
        withRoots { root, _, _ ->
            Files.write(root.resolve("changed.jsonl"), fixture("marker in changed file"))
            Files.write(root.resolve("malformed.jsonl"), "not a transcript\n".encodeToByteArray())
            Files.write(root.resolve("ambiguous.jsonl"), fixture("marker in branch", ambiguous = true))
            Files.write(root.resolve("valid.jsonl"), fixture("marker in exact retained path"))
            val source =
                localReader(beforeOpen = { file ->
                    if (file?.name == "changed.jsonl") Files.delete(root.resolve(file.name))
                })
            runBlocking {
                val result = source.search(allowed(root), "marker")
                assertEquals(
                    "valid.jsonl",
                    result.hits
                        .single()
                        .file.name,
                )
                assertEquals(2, result.skipped)
                assertEquals(1, result.ambiguous)
                assertTrue(result.partial)
            }
        }

    @Test
    fun `file byte and hit limits stop or skip work and report partial results`() =
        runBlocking {
            val loaded = mutableListOf<SavedHistoryFile>()
            val candidates = (1..40).map { file(it) }
            val files =
                searchSavedHistory("missing", { candidates }) { file, _, _ ->
                    loaded += file
                    matching("unrelated")
                }
            assertEquals(candidates.take(SAVED_HISTORY_SEARCH_FILES), loaded)
            assertTrue(files.hits.isEmpty())
            assertTrue(files.partial)

            loaded.clear()
            val hits =
                searchSavedHistory("query", { candidates }) { file, _, _ ->
                    loaded += file
                    matching("${"a".repeat(4094)}QuErY\n${"b".repeat(600)}")
                }
            assertEquals(candidates.take(SAVED_HISTORY_SEARCH_HITS), loaded)
            assertEquals(loaded, hits.hits.map { it.file })
            assertTrue(hits.partial)
            assertTrue(hits.hits.all { it.excerpt.contains("QuErY ") && it.excerpt.length < 170 })

            loaded.clear()
            val large = (1..3).map { file(it, 4 * 1024 * 1024) }
            val bytes =
                searchSavedHistory("query", { large }) { file, limit, onBytes ->
                    loaded += file
                    onBytes(limit)
                    matching("query")
                }
            assertEquals(large.take(2), loaded)
            assertEquals(SAVED_HISTORY_SEARCH_BYTES, bytes.bytesRead)
            assertEquals(1, bytes.skipped)
            assertTrue(bytes.partial)
        }

    @Test
    fun `deadline returns earlier matches but explicit cancellation discards the request`() =
        runBlocking {
            val hits =
                searchSavedHistory("query", { listOf(file(1), file(2)) }, timeoutMillis = 250) { file, _, _ ->
                    if (file == file(2)) awaitCancellation()
                    matching("query")
                }
            assertTrue(hits.partial)
            assertEquals(file(1), hits.hits.single().file)

            val readStarted = CompletableDeferred<Unit>()
            var readClosed = false
            var published = false
            val task =
                async {
                    searchSavedHistory("query", { listOf(file(1)) }) { _, _, _ ->
                        try {
                            readStarted.complete(Unit)
                            awaitCancellation()
                        } finally {
                            readClosed = true
                        }
                    }
                    published = true
                }
            readStarted.await()
            task.cancelAndJoin()
            assertTrue(readClosed)
            assertFalse(published)
        }

    @Test
    fun `disconnect during the final file rejects its late reply`() =
        withRoots { root, _, _ ->
            Files.write(root.resolve("example.jsonl"), fixture("query"))
            var connected = true
            val source = localReader(stillConnected = { connected }, afterExit = { if (it != null) connected = false })
            var published = false
            runBlocking {
                try {
                    source.search(allowed(root), "query")
                    published = true
                } catch (_: CancellationException) {
                    // This also prevents publishing matches from earlier files on this connection.
                }
            }
            assertFalse(connected)
            assertFalse(published)
        }

    @Test
    fun `synthetic search baseline uses the real bounded reader and counts response payload bytes`() =
        withRoots { root, _, _ ->
            val files = 24
            var fixtureBytes = 0
            repeat(files) { index ->
                val text = "継続会話 ${"x".repeat(48 * 1024)}" + if (index == 0) " 日本語の目印" else ""
                val body = fixture(text)
                Files.write(root.resolve("$index.jsonl"), body)
                fixtureBytes += body.size
            }
            val source = localReader()
            runBlocking {
                lateinit var result: SavedHistorySearchResult
                val elapsed = measureTimeMillis { result = source.search(allowed(root), "日本語の目印") }
                assertFalse(result.partial)
                assertEquals(
                    "0.jsonl",
                    result.hits
                        .single()
                        .file.name,
                )
                assertTrue(result.bytesRead > fixtureBytes)
                println(
                    "Saved history search: $files synthetic files, $fixtureBytes fixture bytes, ${result.bytesRead} response bytes, $elapsed ms",
                )
            }
        }

    private fun fixture(
        text: String,
        ambiguous: Boolean = false,
    ): ByteArray =
        buildString {
            appendLine("""{"type":"session","version":3,"id":"same-session-id"}""")
            appendLine("""{"type":"message","id":"a","parentId":null,"message":{"role":"user","content":${JsonPrimitive(text)}}}""")
            if (ambiguous) {
                appendLine("""{"type":"message","id":"b","parentId":"a","message":{"role":"user","content":"left"}}""")
                appendLine("""{"type":"message","id":"c","parentId":"a","message":{"role":"user","content":"right"}}""")
            }
        }.encodeToByteArray()

    private fun matching(text: String): SavedTranscript.RetainedPath =
        SavedTranscript.RetainedPath(listOf(HistoryEntry("a", listOf(HistoryPart(HistoryRole.User, text)), false)))

    private fun file(
        index: Int,
        bytes: Int = 123,
    ) = SavedHistoryFile("$index.jsonl", "1:1:$bytes:1:1")

    private fun allowed(root: Path): SavedHistoryRoot = checkNotNull(SavedHistoryRoot.parse(root.fileName.toString()))

    private fun withRoots(test: (Path, Path, Path) -> Unit) {
        assumeTrue(System.getProperty("os.name") == "Linux")
        assumeTrue(runCatching { ProcessBuilder("python3", "--version").start().waitFor() == 0 }.getOrDefault(false))
        val home = Path.of(System.getProperty("user.home"))
        val first = Files.createTempDirectory(home, ".kelpi-search-test-")
        val second = Files.createTempDirectory(home, ".kelpi-search-test-")
        val otherHost = Files.createTempDirectory(home, ".kelpi-search-test-")
        try {
            test(first, second, otherHost)
        } finally {
            listOf(first, second, otherHost).forEach { it.toFile().deleteRecursively() }
        }
    }

    private fun localReader(
        resolve: (SavedHistoryRoot) -> SavedHistoryRoot = { it },
        beforeOpen: (SavedHistoryFile?) -> Unit = {},
        afterExit: (SavedHistoryFile?) -> Unit = {},
        stillConnected: () -> Boolean = { true },
    ) = SavedPiHistory(
        checkConnection = { if (!stillConnected()) throw CancellationException() },
        exitedSuccessfully = {
            val channel = it as ProcessTransport
            val ok = runInterruptible(Dispatchers.IO) { channel.process.waitFor() == 0 }
            afterExit(channel.file)
            ok
        },
    ) { command ->
        beforeOpen(command.file)
        ProcessTransport(ProcessBuilder(savedPiHistoryCommand(resolve(command.root), command.file)).start(), command.file)
    }

    private class ProcessTransport(
        val process: Process,
        val file: SavedHistoryFile?,
    ) : ByteStreamTransport {
        override suspend fun read(
            destination: ByteArray,
            offset: Int,
            length: Int,
        ): Int = runInterruptible(Dispatchers.IO) { process.inputStream.read(destination, offset, length) }

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int = error("read only")

        override fun close() {
            process.destroyForcibly()
        }
    }
}
