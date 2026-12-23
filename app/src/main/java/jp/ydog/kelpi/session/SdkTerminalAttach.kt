package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.session.ChannelEvent
import jp.ydog.herdr.kt.session.ChannelStream
import jp.ydog.herdr.kt.session.HerdrSession

internal fun sdkTerminalAttach(session: HerdrSession): TerminalAttach =
    TerminalAttach { target, cols, rows ->
        val result =
            TerminalAttachRpc.attach(
                session = session,
                cols = cols,
                rows = rows,
                terminal = target.id.value,
                resizeNotifications = Optional.Value(true),
            )
        SdkTerminalStream(checkNotNull(session.stream(result.channel)))
    }

private class SdkTerminalStream(
    private val stream: ChannelStream,
) : TerminalStream {
    override suspend fun receive(): TerminalEvent =
        when (val event = stream.receive()) {
            is ChannelEvent.Data -> TerminalEvent.Data(event.bytes)
            is ChannelEvent.Resize -> TerminalEvent.Resize(event.cols, event.rows)
            is ChannelEvent.Closed -> TerminalEvent.Closed
        }

    override suspend fun write(bytes: ByteArray) = stream.write(bytes)

    override suspend fun writeAutomaticInput(bytes: ByteArray) = stream.writeAutomaticInput(bytes)

    override suspend fun resize(
        cols: UShort,
        rows: UShort,
    ) = stream.resize(cols, rows)

    override suspend fun close() = stream.close()
}
