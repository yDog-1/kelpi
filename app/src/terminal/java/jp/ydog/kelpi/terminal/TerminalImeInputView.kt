package jp.ydog.kelpi.terminal

import android.content.Context
import android.graphics.Rect
import android.text.InputType
import android.text.Selection
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager

/** Host this view over the renderer; key events must use the renderer's normal key path. */
internal class TerminalImeInputView(
    context: Context,
    private val session: TerminalImeSession,
    private val sendKey: (KeyEvent) -> Boolean,
) : View(context) {
    private var connection: Connection? = null
    private val localKeys = mutableSetOf<Int>()
    private val inputManager get() = context.getSystemService(InputMethodManager::class.java)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!session.isActive()) return false
        val key = event.keyCode
        when (event.action) {
            KeyEvent.ACTION_UP -> {
                if (localKeys.remove(key)) return true
            }

            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount != 0 && key in localKeys) return true
                localKeys.remove(key)
                val current = connection
                if (event.hasNoModifiers()) {
                    if (current?.handlePreeditKey(key) == true) {
                        localKeys += key
                        return true
                    }
                } else if (!KeyEvent.isModifierKey(key) && current?.hasPreedit() == true) {
                    if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed ||
                        key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_NUMPAD_ENTER
                    ) {
                        discardComposition()
                    }
                }
            }

            else -> {
                return false
            }
        }
        return sendKey(event)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        connection?.retire()
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT
        outAttrs.imeOptions =
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_ENTER_ACTION or EditorInfo.IME_ACTION_NONE
        outAttrs.initialSelStart = 0
        outAttrs.initialSelEnd = 0
        return Connection().also { connection = it }
    }

    override fun onFocusChanged(
        gainFocus: Boolean,
        direction: Int,
        previouslyFocusedRect: Rect?,
    ) {
        if (!gainFocus) resetInput()
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) resetInput()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onDetachedFromWindow() {
        resetInput()
        super.onDetachedFromWindow()
    }

    fun discardComposition() {
        if (connection == null) return
        resetInput()
        if (hasFocus() && hasWindowFocus()) inputManager?.restartInput(this)
    }

    private fun resetInput() {
        connection?.retire()
        connection = null
    }

    private inner class Connection : BaseInputConnection(this@TerminalImeInputView, true) {
        private var retired = false
        private var batchDepth = 0
        private val buffer get() = requireNotNull(editable)

        private fun valid() = !retired && session.isActive()

        fun retire() {
            if (retired) return
            retired = true
            if (session.isActive()) session.cancel()
            buffer.clear()
        }

        override fun closeConnection() {
            retire()
            if (connection === this) connection = null
            super.closeConnection()
        }

        override fun beginBatchEdit(): Boolean {
            if (!valid()) return false
            batchDepth++
            return true
        }

        override fun endBatchEdit(): Boolean {
            if (!valid() || batchDepth == 0) return false
            batchDepth--
            updateImeSelection()
            return batchDepth > 0
        }

        override fun setSelection(
            start: Int,
            end: Int,
        ): Boolean {
            if (!valid()) return false
            val result = super.setSelection(start, end)
            updateImeSelection()
            return result
        }

        override fun setComposingText(
            text: CharSequence?,
            newCursorPosition: Int,
        ): Boolean {
            if (!valid()) return false
            val result = super.setComposingText(text, newCursorPosition)
            publishPreedit()
            return result
        }

        override fun setComposingRegion(
            start: Int,
            end: Int,
        ): Boolean {
            if (!valid()) return false
            val result = super.setComposingRegion(start, end)
            publishPreedit()
            return result
        }

        override fun commitText(
            text: CharSequence?,
            newCursorPosition: Int,
        ): Boolean {
            if (!valid()) return false
            val committed = text?.toString().orEmpty()
            if (committed == "\n" && !hasPreedit()) {
                return sendKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            }
            if (!session.commit(committed)) return false
            clearBuffer()
            return true
        }

        override fun finishComposingText(): Boolean {
            if (!valid()) return false
            val result = session.finish()
            clearBuffer()
            return result
        }

        private fun clearBuffer() {
            removeComposingSpans(buffer)
            buffer.clear()
            Selection.setSelection(buffer, 0)
            updateImeSelection()
        }

        override fun deleteSurroundingText(
            beforeLength: Int,
            afterLength: Int,
        ): Boolean =
            if (beforeLength == 0 && afterLength == 0) {
                deleteSurrounding(1, 0, codePoints = false)
            } else {
                deleteSurrounding(beforeLength, afterLength, codePoints = false)
            }

        override fun deleteSurroundingTextInCodePoints(
            beforeLength: Int,
            afterLength: Int,
        ): Boolean = deleteSurrounding(beforeLength, afterLength, codePoints = true)

        private fun deleteSurrounding(
            before: Int,
            after: Int,
            codePoints: Boolean,
        ): Boolean {
            if (!valid() || before < 0 || after < 0) return false
            val start = getComposingSpanStart(buffer)
            val end = getComposingSpanEnd(buffer)
            if (start >= 0 && end > start) {
                val first = Selection.getSelectionStart(buffer).coerceIn(start, end)
                val second = Selection.getSelectionEnd(buffer).coerceIn(start, end)
                val left = minOf(first, second)
                val right = maxOf(first, second)
                val from =
                    if (codePoints) {
                        Character.offsetByCodePoints(buffer, left, -before.coerceAtMost(Character.codePointCount(buffer, start, left)))
                    } else {
                        left - before.coerceAtMost(left - start)
                    }
                val to =
                    if (codePoints) {
                        Character.offsetByCodePoints(buffer, right, after.coerceAtMost(Character.codePointCount(buffer, right, end)))
                    } else {
                        right + after.coerceAtMost(end - right)
                    }
                buffer.delete(right, to)
                buffer.delete(from, left)
                publishPreedit()
                return true
            }
            if (after != 0 || before > 4096) return false
            repeat(before) { sendKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean = valid() && dispatchKeyEvent(event)

        fun hasPreedit(): Boolean {
            val start = getComposingSpanStart(buffer)
            return start >= 0 && getComposingSpanEnd(buffer) > start
        }

        fun handlePreeditKey(key: Int): Boolean {
            val start = getComposingSpanStart(buffer)
            val end = getComposingSpanEnd(buffer)
            if (!valid() || start < 0 || end <= start) return false
            return when (key) {
                KeyEvent.KEYCODE_ESCAPE -> {
                    resetInput()
                    inputManager?.restartInput(this@TerminalImeInputView)
                    true
                }

                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    session.commit(buffer.subSequence(start, end).toString())
                    resetInput()
                    inputManager?.restartInput(this@TerminalImeInputView)
                    true
                }

                KeyEvent.KEYCODE_DEL -> {
                    deleteSurrounding(1, 0, codePoints = true)
                }

                KeyEvent.KEYCODE_SPACE,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                -> {
                    true
                }

                else -> {
                    false
                }
            }
        }

        private fun updateImeSelection() {
            if (batchDepth > 0) return
            inputManager?.updateSelection(
                this@TerminalImeInputView,
                Selection.getSelectionStart(buffer),
                Selection.getSelectionEnd(buffer),
                getComposingSpanStart(buffer),
                getComposingSpanEnd(buffer),
            )
        }

        private fun publishPreedit() {
            val start = getComposingSpanStart(buffer)
            val end = getComposingSpanEnd(buffer)
            session.compose(if (start >= 0 && end >= start) buffer.subSequence(start, end).toString() else "")
            updateImeSelection()
        }
    }
}
