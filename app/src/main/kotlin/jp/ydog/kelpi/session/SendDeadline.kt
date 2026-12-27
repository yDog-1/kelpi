package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.transport.ByteStreamTransport
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

internal class SendDeadline(
    private val nowMillis: () -> Long,
) {
    private val expiresAt = nowMillis() + 15_000

    val remainingMillis: Long get() = expiresAt - nowMillis()

    suspend fun <T> within(block: suspend () -> T): T? = withTimeoutOrNull(remainingMillis) { block() }

    suspend fun <T> withLock(
        mutex: Mutex,
        block: suspend () -> T,
    ): T? {
        val owner = Any()
        return try {
            if (within {
                    mutex.lock(owner)
                    true
                } == true && remainingMillis > 0
            ) {
                block()
            } else {
                null
            }
        } finally {
            if (mutex.holdsLock(owner)) mutex.unlock(owner)
        }
    }
}

internal suspend fun openSocketWithin(
    millis: Long,
    open: suspend () -> ByteStreamTransport,
): ByteStreamTransport? {
    var unclaimed: ByteStreamTransport? = null
    return try {
        withTimeoutOrNull(millis) { open().also { unclaimed = it } }?.also { unclaimed = null }
    } finally {
        unclaimed?.close()
    }
}
