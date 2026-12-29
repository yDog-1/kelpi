package jp.ydog.kelpi.terminal

internal enum class TerminalShortcut(
    val label: String,
    private val code: Byte,
) {
    Escape("Esc", 0x1b),
    Tab("Tab", 0x09),
    Interrupt("Ctrl+C", 0x03),
    EndOfInput("Ctrl+D", 0x04),
    ;

    fun bytes(): ByteArray = byteArrayOf(code)
}

internal data class ShortcutEntry(
    val key: TerminalShortcut,
    val visible: Boolean = true,
)

internal class TerminalShortcutLayout private constructor(
    val entries: List<ShortcutEntry>,
) {
    fun setVisible(
        key: TerminalShortcut,
        visible: Boolean,
    ): TerminalShortcutLayout = TerminalShortcutLayout(entries.map { if (it.key == key) it.copy(visible = visible) else it })

    fun move(
        key: TerminalShortcut,
        offset: Int,
    ): TerminalShortcutLayout {
        val from = entries.indexOfFirst { it.key == key }
        val to = from + offset
        if (to !in entries.indices) return this
        return TerminalShortcutLayout(entries.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun encode(): String = entries.joinToString(",") { if (it.visible) it.key.name else "-${it.key.name}" }

    companion object {
        val Default = TerminalShortcutLayout(TerminalShortcut.entries.map(::ShortcutEntry))
        private val keys = TerminalShortcut.entries.associateBy { it.name }

        fun decode(saved: String?): TerminalShortcutLayout {
            if (saved == null) return Default
            val entries =
                saved
                    .split(',')
                    .mapNotNull { token ->
                        keys[token.removePrefix("-")]?.let { ShortcutEntry(it, visible = !token.startsWith("-")) }
                    }.distinctBy { it.key }
            val present = entries.map { it.key }.toSet()
            return TerminalShortcutLayout(entries + Default.entries.filterNot { it.key in present })
        }
    }
}
