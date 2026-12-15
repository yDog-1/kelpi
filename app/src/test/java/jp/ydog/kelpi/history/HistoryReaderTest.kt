package jp.ydog.kelpi.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class HistoryReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun reader(vararg roots: String) = HistoryReader("host-a", TrustedHistoryBase(tmp.root.toPath()), roots.toList())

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
        val reader = reader("history")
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
        val result = reader("history").browse()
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
        val reader = reader("history")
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

    @Test fun `browse reads a nested root but refuses links in root paths and file names`() {
        val base = tmp.newFolder("private").toPath().toRealPath()
        val root = Files.createDirectories(base.resolve("nested/history"))
        val outside = tmp.newFolder("outside", "history").toPath()
        val valid = root.resolve("ok.jsonl")
        write(valid, fixture("visible", "inside"))
        write(outside.resolve("secret.jsonl"), fixture("secret", "outside"))
        Files.createSymbolicLink(root.resolve("outside.jsonl"), outside.resolve("secret.jsonl"))
        Files.createSymbolicLink(root.resolve("inside.jsonl"), valid.fileName)
        Files.createSymbolicLink(base.resolve("outside-parent"), outside.parent)
        Files.createSymbolicLink(base.resolve("inside-root"), root)

        val result =
            HistoryReader(
                "host",
                TrustedHistoryBase(base),
                listOf("nested/history", "outside-parent/history", "inside-root"),
            ).browse()
        assertEquals(ConversationId("host", root, "ok.jsonl", "visible"), result.conversations.single().id)
        assertEquals(Files.size(valid), result.bytesRead)
        assertEquals(
            setOf(
                "$root/outside.jsonl",
                "$root/inside.jsonl",
                "$base/outside-parent/history",
                "$base/inside-root",
            ),
            result.rejected.map { it.substringBefore(": ") }.toSet(),
        )
        assertEquals(4, result.rejected.size)
    }

    @Test fun `canonical aliases of the trusted base preserve conversation identity`() {
        val base = tmp.newFolder("private").toPath()
        val root = Files.createDirectory(base.resolve("history"))
        val alias = Files.createSymbolicLink(tmp.root.toPath().resolve("alias"), base)
        write(root.resolve("ok.jsonl"), fixture("same", "inside"))

        val result = HistoryReader("host", TrustedHistoryBase(alias), listOf("history")).browse()
        assertTrue(result.rejected.isEmpty())
        assertEquals(ConversationId("host", root.toRealPath(), "ok.jsonl", "same"), result.conversations.single().id)
    }

    @Test fun `root requests reject absolute paths and ambiguous child paths`() {
        val absolute =
            tmp.root
                .toPath()
                .resolve("history")
                .toString()
        for (path in listOf(absolute, "", ".", "..", "../outside", "nested/../history", "./history", "nested//history", "history/")) {
            assertThrows(path, IllegalArgumentException::class.java) { reader(path) }
        }
        assertThrows(IllegalArgumentException::class.java) { reader("history", "history") }
    }
}
