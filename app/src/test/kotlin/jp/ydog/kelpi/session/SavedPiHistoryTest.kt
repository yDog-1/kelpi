package jp.ydog.kelpi.session

import jp.ydog.kelpi.history.HistoryRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

class SavedPiHistoryTest {
    private val header = """{"type":"session","version":3,"id":"example"}"""
    private val user = """{"type":"message","id":"a","parentId":null,"message":{"role":"user","content":"日本語の質問"}}"""
    private val assistant =
        """{"type":"message","id":"b","parentId":"a","message":{"role":"assistant","content":[""" +
            """{"type":"text","text":"回答"},{"type":"toolCall","name":"read","arguments":{"path":"test.txt"}},""" +
            """{"type":"thinking","thinking":"not shown"}]}}"""
    private val tool =
        """{"type":"message","id":"c","parentId":"b","message":{"role":"toolResult","toolName":"read",""" +
            """"content":[{"type":"text","text":"結果"}]}}"""

    private fun fixture(vararg entries: String): ByteArray =
        (listOf(header) + entries).joinToString("\n", postfix = "\n").encodeToByteArray()

    @Test
    fun `single chain is a retained path not an active position and keeps text and tool interactions`() {
        val history = decodeSavedTranscript(fixture(user, assistant, tool)) as SavedTranscript.RetainedPath
        assertEquals(listOf("a", "b", "c"), history.entries.map { it.id })
        val parts = history.entries.flatMap { it.parts }
        assertEquals(listOf(HistoryRole.User, HistoryRole.Assistant, HistoryRole.ToolCall, HistoryRole.ToolResult), parts.map { it.role })
        assertEquals(listOf("日本語の質問", "回答", """{"path":"test.txt"}""", "結果"), parts.map { it.text })
        assertTrue(history.entries[1].omitted)
        assertFalse(history.entries[0].omitted)
    }

    @Test
    fun `ambiguous branches are never selected by file order and broken chains are rejected`() {
        assertEquals(
            SavedTranscript.Ambiguous,
            decodeSavedTranscript(fixture(user, assistant, tool.replace("\"parentId\":\"b\"", "\"parentId\":\"a\""))),
        )
        assertThrows(IllegalArgumentException::class.java) { decodeSavedTranscript(fixture(user, tool)) }
        assertThrows(IllegalArgumentException::class.java) { decodeSavedTranscript(fixture(user, user)) }
        assertThrows(IllegalArgumentException::class.java) { decodeSavedTranscript(fixture(user).dropLast(1).toByteArray()) }
    }

    @Test
    fun `reader is confined to explicitly allowed directory and the selected file revision`() {
        assumeTrue(System.getProperty("os.name") == "Linux")
        assumeTrue(runCatching { ProcessBuilder("python3", "--version").start().waitFor(5, TimeUnit.SECONDS) }.getOrDefault(false))
        val root = Files.createTempDirectory(Path.of(System.getProperty("user.home")), ".kelpi-history-test-")
        try {
            val transcript = fixture(user, assistant, tool)
            val file = root.resolve("履歴.jsonl")
            Files.write(file, transcript)
            Files.createSymbolicLink(root.resolve("alias.jsonl"), file.fileName)
            Files.createDirectory(root.resolve("directory.jsonl"))
            val allowed = checkNotNull(SavedHistoryRoot.parse(root.fileName.toString()))
            assertNull(SavedHistoryRoot.parse("${root.fileName}/../other"))
            assertNull(SavedHistoryRoot.parse(root.toString()))
            val (listed, json) = execute(savedPiHistoryCommand(allowed, null))
            assertEquals(0, listed)
            val item =
                Json
                    .parseToJsonElement(json.decodeToString())
                    .jsonArray
                    .single()
                    .jsonObject
            val selected = SavedHistoryFile(item.getValue("name").jsonPrimitive.content, item.getValue("revision").jsonPrimitive.content)
            assertEquals("履歴.jsonl", selected.name)
            val command = savedPiHistoryCommand(allowed, selected)
            val (read, body) = execute(command)
            assertEquals(0, read)
            assertTrue(transcript.contentEquals(body))
            assertTrue(transcript.contentEquals(Files.readAllBytes(file)))
            assertEquals(1, execute(savedPiHistoryCommand(allowed, SavedHistoryFile("alias.jsonl", selected.revision))).first)
            Files.delete(file)
            Files.write(file, fixture(user))
            val (changed, rejected) = execute(command)
            assertEquals(1, changed)
            assertTrue(rejected.isEmpty())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun execute(command: List<String>): Pair<Int, ByteArray> {
        val process = ProcessBuilder(command).start()
        try {
            // These fixture responses fit in the pipe.
            check(process.waitFor(5, TimeUnit.SECONDS))
            return process.exitValue() to process.inputStream.readAllBytes()
        } finally {
            process.destroyForcibly()
        }
    }
}
