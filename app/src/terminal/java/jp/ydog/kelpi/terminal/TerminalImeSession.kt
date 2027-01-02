package jp.ydog.kelpi.terminal

/** One pane attachment's input lifetime. All calls must run on the UI thread. */
internal class TerminalImeSession(
    private val sendText: (ByteArray) -> Unit,
    private val showPreedit: (String) -> Unit,
) {
    private var active = true

    fun compose(text: String): Boolean {
        if (!active) return false
        showPreedit(text)
        return true
    }

    fun commit(text: String): Boolean {
        if (!active) return false
        if (text.any { Character.isISOControl(it) }) return false
        clearPreedit()
        if (text.isNotEmpty()) sendText(text.toByteArray(Charsets.UTF_8))
        return true
    }

    fun finish(): Boolean {
        if (!active) return false
        clearPreedit()
        return true
    }

    fun cancel(): Boolean {
        if (!active) return false
        clearPreedit()
        return true
    }

    fun invalidate() {
        if (!active) return
        active = false
        clearPreedit()
    }

    fun isActive(): Boolean = active

    private fun clearPreedit() {
        showPreedit("")
    }
}
