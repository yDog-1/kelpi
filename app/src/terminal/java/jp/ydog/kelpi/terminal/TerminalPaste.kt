package jp.ydog.kelpi.terminal

internal class TerminalPaste private constructor(
    private val text: String,
) {
    fun encode(bracketed: Boolean): ByteArray? =
        when {
            bracketed -> "\u001b[200~$text\u001b[201~".encodeToByteArray()
            '\n' in text -> null
            else -> text.encodeToByteArray()
        }

    companion object {
        fun from(text: String): TerminalPaste? {
            val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
            // Escape and C1 characters can break out of the paste or act as terminal input.
            if (normalized.isEmpty() || normalized.any { it != '\n' && it.isISOControl() }) return null
            return TerminalPaste(normalized)
        }
    }
}
