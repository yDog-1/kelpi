package jp.ydog.kelpi.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class TerminalShortcutLayoutTest {
    @Test
    fun defaultRowContainsTheDocumentedKeysInOrder() {
        assertEquals(listOf("Esc", "Tab", "Ctrl+C", "Ctrl+D"), TerminalShortcutLayout.decode(null).visibleLabels())
    }

    @Test
    fun reorderedAndHiddenKeysSurviveReopeningAndCanBeReset() {
        val edited =
            TerminalShortcutLayout.Default
                .move(TerminalShortcut.Tab, -1)
                .setVisible(TerminalShortcut.Interrupt, false)
                .setVisible(TerminalShortcut.Escape, false)
        val reopened = TerminalShortcutLayout.decode(edited.encode())
        assertEquals(listOf("Tab", "Ctrl+D"), reopened.visibleLabels())
        assertEquals(listOf("Tab", "Esc", "Ctrl+D"), reopened.setVisible(TerminalShortcut.Escape, true).visibleLabels())
        assertEquals(
            listOf("Esc", "Tab", "Ctrl+C", "Ctrl+D"),
            TerminalShortcutLayout.decode(TerminalShortcutLayout.Default.encode()).visibleLabels(),
        )
    }

    @Test
    fun savedLayoutsIgnoreUnknownAndDuplicateKeysAndIncludeMissingDefaults() {
        assertEquals(
            listOf("Ctrl+D", "Esc", "Ctrl+C"),
            TerminalShortcutLayout.decode("EndOfInput,Unknown,-Tab,EndOfInput,Tab").visibleLabels(),
        )
    }

    @Test
    fun eachShortcutEncodesOneDocumentedByte() {
        assertEquals(
            mapOf("Esc" to 0x1b, "Tab" to 0x09, "Ctrl+C" to 0x03, "Ctrl+D" to 0x04),
            TerminalShortcut.entries.associate { it.label to it.bytes().single().toInt() },
        )
    }

    private fun TerminalShortcutLayout.visibleLabels() = entries.filter { it.visible }.map { it.key.label }
}
