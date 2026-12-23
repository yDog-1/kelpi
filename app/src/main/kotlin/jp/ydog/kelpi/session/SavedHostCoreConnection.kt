package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.session.ForegroundConnection.Command
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun savedHostCoreConnection(open: suspend (Command) -> ByteStreamTransport): CoreConnection {
    val uidLock = Mutex()
    var uid: UInt? = null
    return CoreConnection(
        openCore = { open(Command.CORE) },
        openSocket = { pid ->
            val remoteUid = uidLock.withLock { uid ?: readRemoteUid(open(Command.UserId)).also { uid = it } }
            open(Command.PiSocket("/tmp/kelpi-pi-$remoteUid/$pid.sock"))
        },
    )
}

private suspend fun readRemoteUid(transport: ByteStreamTransport): UInt {
    try {
        val output = ByteArray(12)
        var size = 0
        while (size < output.size) {
            val read = transport.read(output, size, output.size - size)
            if (read == -1) break
            check(read in 1..(output.size - size))
            size += read
        }
        val line = output.decodeToString(endIndex = size)
        check(line.endsWith('\n') && line.length in 2..11)
        val uid = line.dropLast(1)
        check(uid.all { it in '0'..'9' })
        return uid.toUInt().also { check(it.toString() == uid) }
    } finally {
        transport.close()
    }
}
