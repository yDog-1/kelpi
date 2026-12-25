package jp.ydog.kelpi.session

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** An engine consumes remote events in order. Remote resize must not emit a viewport resize. */
interface TerminalEngine {
    fun output(bytes: ByteArray)

    fun remoteResize(
        cols: UShort,
        rows: UShort,
    )
}

internal sealed interface TerminalEvent {
    data class Data(
        val bytes: ByteArray,
    ) : TerminalEvent

    data class Resize(
        val cols: UShort,
        val rows: UShort,
    ) : TerminalEvent

    data object Closed : TerminalEvent
}

internal fun interface TerminalAttach {
    suspend fun open(
        target: TerminalTarget,
        cols: UShort,
        rows: UShort,
    ): TerminalStream
}

internal interface TerminalStream {
    suspend fun receive(): TerminalEvent

    suspend fun write(bytes: ByteArray)

    suspend fun writeAutomaticInput(bytes: ByteArray)

    suspend fun resize(
        cols: UShort,
        rows: UShort,
    )

    suspend fun close()
}

/** One attachment generation. Retain this instance in engine callbacks, not a mutable current stream. */
class TerminalAttachment internal constructor(
    private val stream: TerminalStream,
    private val engine: TerminalEngine,
) {
    private val lock = Mutex()
    private var active = true
    private val receiveLock = Mutex()

    /** Read until Core closes the stream. Only one reader may deliver events at a time. */
    suspend fun receive() {
        receiveLock.withLock {
            try {
                while (true) {
                    if (lock.withLock { !active }) return
                    when (val event = stream.receive()) {
                        is TerminalEvent.Data -> {
                            lock.withLock { if (active) engine.output(event.bytes) }
                        }

                        is TerminalEvent.Resize -> {
                            lock.withLock { if (active) engine.remoteResize(event.cols, event.rows) }
                        }

                        TerminalEvent.Closed -> {
                            lock.withLock { active = false }
                            return
                        }
                    }
                }
            } catch (failure: Throwable) {
                try {
                    close()
                } catch (closeFailure: Throwable) {
                    if (closeFailure !== failure) failure.addSuppressed(closeFailure)
                }
                throw failure
            }
        }
    }

    suspend fun write(bytes: ByteArray): Boolean =
        lock.withLock {
            if (!active) return@withLock false
            stream.write(bytes)
            true
        }

    suspend fun automaticInput(bytes: ByteArray) {
        lock.withLock { if (active) stream.writeAutomaticInput(bytes) }
    }

    suspend fun viewportResize(
        cols: UShort,
        rows: UShort,
    ) {
        lock.withLock { if (active) stream.resize(cols, rows) }
    }

    suspend fun close() {
        withContext(NonCancellable) {
            lock.withLock {
                if (!active) return@withLock
                active = false
                stream.close()
            }
        }
    }
}

/** Own one instance per engine; replacement invalidates the previous generation first. */
internal class TerminalAttachmentOwner(
    private val engine: TerminalEngine,
    private val attach: TerminalAttach,
) {
    private val lock = Mutex()
    private var current: TerminalAttachment? = null

    suspend fun attach(
        target: TerminalTarget,
        cols: UShort,
        rows: UShort,
    ): TerminalAttachment =
        lock.withLock {
            current?.close()
            current = null
            TerminalAttachment(attach.open(target, cols, rows), engine).also { current = it }
        }

    suspend fun close() {
        withContext(NonCancellable) {
            lock.withLock {
                val previous = current
                current = null
                previous?.close()
            }
        }
    }
}
