package jp.ydog.kelpi.terminal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal data class Grid(
    val columns: UShort,
    val rows: UShort,
) {
    val rendererSize get() = rows.toInt() to columns.toInt()
}

internal sealed interface PaneInput {
    class Keyboard(
        val bytes: ByteArray,
    ) : PaneInput

    class Paste(
        val text: TerminalPaste,
        private val release: () -> Unit,
    ) : PaneInput {
        val result = CompletableDeferred<TerminalPasteResult>()
        private val state = AtomicReference(State.Queued)
        private val released = AtomicBoolean(false)

        fun beginWrite(): Boolean = state.compareAndSet(State.Queued, State.Writing)

        fun stopWaiting(): TerminalPasteResult {
            val previous = state.getAndSet(State.Abandoned)
            result.cancel()
            if (previous == State.Queued) finished()
            return if (previous == State.Writing) TerminalPasteResult.DeliveryUnknown else TerminalPasteResult.NotSent
        }

        fun finished() {
            if (released.compareAndSet(false, true)) release()
        }

        private enum class State { Queued, Writing, Abandoned }
    }

    class Reply(
        val bytes: ByteArray,
    ) : PaneInput

    class Viewport(
        val grid: Grid,
    ) : PaneInput
}

internal class PaneInputQueue(
    private val pasteWaitMillis: Long = 10_000,
) {
    private val pastePending = AtomicBoolean(false)
    private val queue =
        Channel<PaneInput>(Channel.UNLIMITED, onUndeliveredElement = {
            if (it is PaneInput.Paste) {
                it.result.complete(TerminalPasteResult.NotSent)
                it.finished()
            }
        })

    fun offer(input: PaneInput) {
        queue.trySend(input)
    }

    suspend fun paste(text: String): TerminalPasteResult {
        val parsed = TerminalPaste.from(text) ?: return TerminalPasteResult.InvalidText
        if (!pastePending.compareAndSet(false, true)) return TerminalPasteResult.NotSent
        val paste = PaneInput.Paste(parsed) { pastePending.set(false) }
        if (queue.trySend(paste).isFailure) {
            paste.finished()
            return TerminalPasteResult.NotSent
        }
        return try {
            withTimeoutOrNull(pasteWaitMillis) { paste.result.await() } ?: paste.stopWaiting()
        } catch (cancelled: CancellationException) {
            paste.stopWaiting()
            throw cancelled
        }
    }

    suspend fun drain(
        pasteBytes: suspend (TerminalPaste) -> ByteArray?,
        write: suspend (ByteArray) -> Boolean,
        pasteWrite: suspend (ByteArray) -> Boolean = write,
        reply: suspend (ByteArray) -> Unit,
        resize: suspend (Grid) -> Unit,
    ) {
        for (input in queue) {
            when (input) {
                is PaneInput.Keyboard -> write(input.bytes)
                is PaneInput.Paste -> writePaste(input, pasteBytes, pasteWrite)
                is PaneInput.Reply -> reply(input.bytes)
                is PaneInput.Viewport -> resize(input.grid)
            }
        }
    }

    private suspend fun writePaste(
        input: PaneInput.Paste,
        pasteBytes: suspend (TerminalPaste) -> ByteArray?,
        write: suspend (ByteArray) -> Boolean,
    ) {
        if (!input.result.isActive) return
        var outcome = TerminalPasteResult.NotSent
        try {
            val bytes = pasteBytes(input.text)
            if (bytes == null) {
                outcome = TerminalPasteResult.MultilineUnsupported
            } else if (input.beginWrite()) {
                outcome = TerminalPasteResult.DeliveryUnknown
                outcome = if (write(bytes)) TerminalPasteResult.Sent else TerminalPasteResult.NotSent
            }
        } finally {
            input.result.complete(outcome)
            input.finished()
        }
    }

    fun discard() = queue.cancel()
}
