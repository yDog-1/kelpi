package jp.ydog.kelpi.hoststorage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class HostResolverTest {
    private val address = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    @Test
    fun `returns addresses and sanitizes lookup failures`() =
        runBlocking {
            val resolver =
                HostResolver { host ->
                    if (host == "missing") throw UnknownHostException("sensitive host")
                    listOf(address)
                }
            assertEquals(listOf(address), resolver.resolve("example", 1_000))
            try {
                resolver.resolve("missing", 1_000)
                fail("expected resolution failure")
            } catch (error: HostResolutionException) {
                assertFalse(error.toString().contains("sensitive host"))
                assertFalse(error.cause.toString().contains("sensitive host"))
            }
        }

    @Test
    fun `deadline discards late result and saturated workers reject immediately`() =
        runBlocking {
            val started = CountDownLatch(2)
            val release = CountDownLatch(1)
            val resolver =
                HostResolver {
                    started.countDown()
                    release.await()
                    listOf(address)
                }
            try {
                val first = async(Dispatchers.Default) { resolver.resolve("one", 200) }
                val second = async(Dispatchers.Default) { resolver.resolve("two", 200) }
                assertTrue(started.await(2, TimeUnit.SECONDS))
                try {
                    resolver.resolve("three", 1_000)
                    fail("expected saturation")
                } catch (_: HostResolutionException) {
                }
                for (job in listOf(first, second)) {
                    try {
                        job.await()
                        fail("expected timeout")
                    } catch (_: TimeoutCancellationException) {
                    }
                }
            } finally {
                release.countDown()
            }
        }

    @Test
    fun `caller cancellation does not wait for native lookup`() =
        runBlocking {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val resolver =
                HostResolver {
                    started.countDown()
                    release.await()
                    listOf(address)
                }
            try {
                val job = launch(Dispatchers.Default) { resolver.resolve("host", 10_000) }
                assertTrue(started.await(2, TimeUnit.SECONDS))
                withTimeout(1_000) { job.cancelAndJoin() }
                assertTrue(job.isCancelled)
            } finally {
                release.countDown()
            }
        }
}
