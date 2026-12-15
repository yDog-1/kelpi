package jp.ydog.kelpi.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class HistoryReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun write(
        path: java.nio.file.Path,
        text: String,
    ) {
        Files.write(path, text.toByteArray())
    }

    private fun fixture(
        id: String,
        message: String,
    ) = """{"type":"session","version":3,"id":"$id","timestamp":"2024-01-01T00:00:00.000Z","cwd":"/tmp"}
{"type":"message","id":"a1b2c3d4","parentId":null,"timestamp":"2024-01-01T00:00:01.000Z","message":{"role":"user","content":"$message","timestamp":1704067201000}}
"""

    @Test fun `browse and search preserve distinct paths even with identical session ids`() {
        val root = tmp.newFolder("history").toPath()
        write(root.resolve("live.jsonl"), fixture("same", "synthetic live message"))
        write(root.resolve("ended.jsonl"), fixture("same", "synthetic ended message"))
        val reader = HistoryReader("host-a", listOf(root))
        val result = reader.browse()
        assertTrue(result.rejected.isEmpty())
        assertEquals(listOf("ended.jsonl", "live.jsonl"), result.conversations.map { it.id.file })
        assertEquals(listOf("same", "same"), result.conversations.map { it.id.sessionId })
        assertEquals(
            "host-a",
            result.conversations
                .first()
                .id.host,
        )
        assertEquals(
            "synthetic ended message",
            reader
                .search("ENDED")
                .conversations
                .single()
                .messages
                .single()
                .text,
        )
        assertTrue(reader.search("not present").conversations.isEmpty())
        assertEquals(Files.size(root.resolve("live.jsonl")) + Files.size(root.resolve("ended.jsonl")), result.bytesRead)
    }

    @Test fun `invalid oversized and incomplete files are rejected without hiding valid files`() {
        val root = tmp.newFolder("history").toPath()
        write(root.resolve("ok.jsonl"), fixture("ok", "visible"))
        write(root.resolve("partial.jsonl"), fixture("partial", "incomplete").dropLast(1))
        write(root.resolve("bad.jsonl"), "not json\n")
        write(root.resolve("large.jsonl"), "x".repeat(4 * 1024 * 1024 + 1))
        write(root.resolve("ambiguous.jsonl"), fixture("one", "hidden").replace("\"id\":\"one\"", "\"id\":\"one\",\"\\u0069d\":\"two\""))
        val result = HistoryReader("host", listOf(root)).browse()
        assertEquals(listOf("ok"), result.conversations.map { it.id.sessionId })
        assertEquals(4, result.rejected.size)
    }

    @Test fun `search includes assistant text blocks and excludes non-text blocks`() {
        val root = tmp.newFolder("history").toPath()
        write(
            root.resolve("blocks.jsonl"),
            fixture("blocks", "question") +
                """{"type":"message","message":{"role":"assistant","content":[{"type":"thinking","thinking":"secret"},{"type":"text","text":"answer"}]}}
""",
        )
        val reader = HistoryReader("host", listOf(root))
        assertEquals(
            "answer",
            reader
                .search("answer")
                .conversations
                .single()
                .messages
                .last()
                .text,
        )
        assertTrue(reader.search("secret").conversations.isEmpty())
    }

    @Test fun `symlink files and roots cannot expose outside content`() {
        val root = tmp.newFolder("history").toPath()
        val outside = tmp.newFolder("outside").toPath()
        write(outside.resolve("secret.jsonl"), fixture("secret", "outside"))
        Files.createSymbolicLink(root.resolve("link.jsonl"), outside.resolve("secret.jsonl"))
        val link = tmp.root.toPath().resolve("linked-root")
        Files.createSymbolicLink(link, outside)
        val result = HistoryReader("host", listOf(root, link)).browse()
        assertTrue(result.conversations.isEmpty())
        assertEquals(2, result.rejected.size)
    }
}
