package jp.ydog.kelpi.terminal

import kotlinx.coroutines.channels.Channel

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

    class Reply(
        val bytes: ByteArray,
    ) : PaneInput

    class Viewport(
        val grid: Grid,
    ) : PaneInput
}

internal class PaneInputQueue {
    private val queue = Channel<PaneInput>(Channel.UNLIMITED)

    fun offer(input: PaneInput) {
        queue.trySend(input)
    }

    suspend fun drain(send: suspend (PaneInput) -> Unit) {
        for (input in queue) send(input)
    }

    fun discard() = queue.cancel()
}
