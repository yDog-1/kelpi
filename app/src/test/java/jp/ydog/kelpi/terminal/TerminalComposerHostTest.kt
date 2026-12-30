package jp.ydog.kelpi.terminal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TerminalComposerHostTest {
    @Test
    fun doubleActivationClaimsSendingBeforeLaunching() =
        runBlocking {
            val result = CompletableDeferred<TerminalPasteResult>()
            var calls = 0
            val host = TerminalComposerHost(this)
            host.open(
                TerminalComposerTarget({ true }) {
                    calls++
                    result.await()
                },
            )
            host.edit("draft")
            host.send()
            host.send()
            yield()
            assertEquals(1, calls)
            result.complete(TerminalPasteResult.NotSent)
            yield()
            assertEquals("draft", host.draft)
        }

    @Test
    fun committedTextCanBeEditedOrCancelledBeforeExplicitPaste() =
        runBlocking {
            val delivered = mutableListOf<String>()
            val target =
                TerminalComposerTarget({ true }) {
                    delivered += it
                    TerminalPasteResult.Sent
                }
            val host = TerminalComposerHost(this)
            host.open(target)
            host.edit("こんにちは")
            host.close()
            yield()
            assertEquals(emptyList<String>(), delivered)

            host.open(target)
            assertEquals("", host.draft)
            host.edit("一行目\n二行")
            host.edit("一行目\n二行目！")
            yield()
            assertEquals(emptyList<String>(), delivered)

            host.send()
            yield()
            assertEquals(listOf("一行目\n二行目！"), delivered)
            assertEquals(null, host.target)
            assertEquals("", host.draft)
        }

    @Test
    fun rejectedDraftStaysBoundToOriginalPaneAfterItDisconnects() =
        runBlocking {
            val delivered = mutableListOf<String>()
            var available = true
            val original =
                TerminalComposerTarget({ available }) {
                    delivered += it
                    TerminalPasteResult.MultilineUnsupported
                }
            val replacement = TerminalComposerTarget({ true }) { error("retargeted") }
            val host = TerminalComposerHost(this)
            val draft = "一行目\n二行目"
            host.open(original)
            host.edit(draft)
            host.send()
            yield()
            assertEquals(draft, host.draft)

            available = false
            host.open(replacement)
            host.send()
            yield()
            assertSame(original, host.target)
            assertEquals(draft, host.draft)
            assertEquals(listOf(draft), delivered)
        }
}
