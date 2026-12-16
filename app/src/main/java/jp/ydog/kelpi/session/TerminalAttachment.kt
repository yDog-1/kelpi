package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession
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

internal interface TerminalStream {
    suspend fun receive(): ChannelEvent

    suspend fun write(bytes: ByteArray)

    suspend fun writeAutomaticInput(bytes: ByteArray)

    suspend fun resize(
        cols: UShort,
        rows: UShort,
    )

    suspend fun close()
}

private class SdkTerminalStream(
    private val stream: ChannelStream,
) : TerminalStream {
    override suspend fun receive(): ChannelEvent = stream.receive()

    override suspend fun write(bytes: ByteArray) = stream.write(bytes)

    override suspend fun writeAutomaticInput(bytes: ByteArray) = stream.writeAutomaticInput(bytes)

    override suspend fun resize(
        cols: UShort,
        rows: UShort,
    ) = stream.resize(cols, rows)

    override suspend fun close() = stream.close()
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
                        is ChannelEvent.Data -> {
                            lock.withLock { if (active) engine.output(event.bytes) }
                        }

                        is ChannelEvent.Resize -> {
                            lock.withLock { if (active) engine.remoteResize(event.cols, event.rows) }
                        }

                        is ChannelEvent.Closed -> {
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

    suspend fun write(bytes: ByteArray) {
        lock.withLock { if (active) stream.write(bytes) }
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
class TerminalAttachmentOwner internal constructor(
    private val engine: TerminalEngine,
    private val open: suspend (TerminalTarget, UShort, UShort) -> TerminalStream,
) {
    constructor(session: HerdrSession, engine: TerminalEngine) : this(
        engine,
        { target, cols, rows ->
            val result =
                TerminalAttachRpc.attach(
                    session = session,
                    cols = cols,
                    rows = rows,
                    terminal = target.id.value,
                    resizeNotifications = Optional.Value(true),
                )
            SdkTerminalStream(checkNotNull(session.stream(result.channel)))
        },
    )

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
            TerminalAttachment(open(target, cols, rows), engine).also { current = it }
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
