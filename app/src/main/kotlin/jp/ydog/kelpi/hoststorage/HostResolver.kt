package jp.ydog.kelpi.hoststorage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class HostResolutionException : IOException("Host resolution failed")

internal class HostResolver(
    private val lookup: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) {
    private val executor =
        ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, SynchronousQueue()) { task ->
            Thread(task, "kelpi-dns").apply { isDaemon = true }
        }

    suspend fun resolve(
        host: String,
        remainingMillis: Long,
    ): List<InetAddress> =
        withTimeout(remainingMillis) {
            suspendCancellableCoroutine { continuation ->
                try {
                    executor.execute {
                        try {
                            continuation.resume(lookup(host))
                        } catch (error: CancellationException) {
                            continuation.cancel(error)
                        } catch (_: Exception) {
                            continuation.resumeWithException(HostResolutionException())
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    continuation.resumeWithException(HostResolutionException())
                }
            }
        }
}

internal val hostResolver = HostResolver()
