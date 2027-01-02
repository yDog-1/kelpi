package jp.ydog.kelpi.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TerminalImeSessionTest {
    @Test
    fun candidateChangesAndCancelNeverReachPane() {
        val sent = mutableListOf<ByteArray>()
        val visible = mutableListOf<String>()
        val ime = TerminalImeSession({ sent += it }, { visible += it })

        ime.compose("にほん")
        ime.compose("日本")
        ime.compose("二本")
        ime.cancel()

        assertEquals(emptyList<ByteArray>(), sent)
        assertEquals(listOf("にほん", "日本", "二本", ""), visible)
    }

    @Test
    fun commitAndFinishSendOnlyFinalTextOnce() {
        val sent = mutableListOf<ByteArray>()
        val ime = TerminalImeSession({ sent += it }, {})
        ime.compose("にほん")
        ime.compose("日本")
        ime.commit("日本")
        ime.finish()

        assertEquals(1, sent.size)
        assertEquals("日本", sent.single().toString(Charsets.UTF_8))
    }

    @Test
    fun controlTextIsRejectedWithoutSendingOrClearingPreedit() {
        val sent = mutableListOf<ByteArray>()
        val visible = mutableListOf<String>()
        val ime = TerminalImeSession({ sent += it }, { visible += it })
        ime.compose("日本")
        assertFalse(ime.commit("日本\n"))
        assertFalse(ime.commit("\r"))
        assertFalse(ime.commit("\u001b"))
        assertEquals(emptyList<ByteArray>(), sent)
        assertEquals(listOf("日本"), visible)
    }

    @Test
    fun finishDoesNotCommitAndInvalidatedSessionCannotReachReplacement() {
        val old = mutableListOf<String>()
        val replacement = mutableListOf<String>()
        val first = TerminalImeSession({ old += it.toString(Charsets.UTF_8) }, {})
        val second = TerminalImeSession({ replacement += it.toString(Charsets.UTF_8) }, {})
        first.compose("確定")
        first.finish()
        first.compose("未確定")
        first.invalidate()

        assertFalse(first.commit("未確定"))
        assertFalse(first.finish())
        second.commit("a")
        assertEquals(emptyList<String>(), old)
        assertEquals(listOf("a"), replacement)
    }
}
