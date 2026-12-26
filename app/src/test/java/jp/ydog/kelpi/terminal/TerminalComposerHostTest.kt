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
    fun rejectedDraftKeepsOriginalTargetAndIsNotResentOnReopen() =
        runBlocking {
            var calls = 0
            val original =
                TerminalComposerTarget({ true }) {
                    calls++
                    TerminalPasteResult.InvalidText
                }
            val replacement = TerminalComposerTarget({ true }) { error("retargeted") }
            val host = TerminalComposerHost(this)
            host.open(original)
            host.edit("draft")
            host.send()
            yield()
            host.open(replacement)
            assertSame(original, host.target)
            assertEquals("draft", host.draft)
            assertEquals(1, calls)
        }
}
