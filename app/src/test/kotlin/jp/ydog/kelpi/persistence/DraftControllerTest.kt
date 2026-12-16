package jp.ydog.kelpi.persistence

import jp.ydog.kelpi.session.PiSessionId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DraftControllerTest {
    private val session = PiSessionId("one")

    private fun eventually(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out waiting for draft" }
            Thread.sleep(5)
        }
    }

    @Test
    fun loadingAndAcceptedSendPreserveDrafts() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val memory = InMemoryDraftPersistence().apply { write(session, "old") }
        val store =
            object : DraftPersistence by memory {
                override fun read(session: PiSessionId): String? {
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    return memory.read(session)
                }
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = DraftController(store, scope, Dispatchers.IO)
            controller.load(session)
            check(started.await(5, TimeUnit.SECONDS))
            assertFalse(controller.edit(session, "blocked"))
            release.countDown()
            eventually { controller.drafts.value[session]?.loading == false }
            assertEquals(
                "old",
                controller.drafts.value
                    .getValue(session)
                    .text,
            )
            controller.edit(session, "first")
            controller.edit(session, "second")
            eventually { memory.read(session) == "second" }
            val secondRevision =
                controller.drafts.value
                    .getValue(session)
                    .revision
            controller.clearIfUnchanged(session, "first", secondRevision)
            assertEquals(
                "second",
                controller.drafts.value
                    .getValue(session)
                    .text,
            )
            controller.edit(session, "third")
            controller.edit(session, "second")
            controller.clearIfUnchanged(session, "second", secondRevision)
            assertEquals(
                "second",
                controller.drafts.value
                    .getValue(session)
                    .text,
            )
            controller.clearIfUnchanged(
                session,
                "second",
                controller.drafts.value
                    .getValue(session)
                    .revision,
            )
            eventually { memory.read(session) == null }
            val other = PiSessionId("other")
            controller.load(other)
            eventually { controller.drafts.value[other]?.loading == false }
            controller.edit(other, "separate")
            eventually { memory.read(other) == "separate" }
            assertEquals(null, memory.read(session))
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    @Test
    fun ownersSurviveReattachmentAndAcknowledgeOnlyCommittedRevisions() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stores = mutableMapOf<HostProfileId, InMemoryDraftPersistence>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val owners =
                DraftOwners(scope, Dispatchers.IO) { host ->
                    val memory = stores.getOrPut(host) { InMemoryDraftPersistence() }
                    object : DraftPersistence by memory {
                        override fun write(
                            session: PiSessionId,
                            text: String,
                        ) {
                            if (text == "first") {
                                started.countDown()
                                check(release.await(5, TimeUnit.SECONDS))
                            }
                            memory.write(session, text)
                        }
                    }
                }
            val host = HostProfileId("host")
            val first = owners.forHost(host)
            first.load(session)
            eventually { first.drafts.value[session]?.loading == false }
            first.edit(session, "first")
            check(started.await(5, TimeUnit.SECONDS))
            val reattached = owners.forHost(host)
            reattached.edit(session, "newer")
            assertEquals(
                0,
                reattached.drafts.value
                    .getValue(session)
                    .savedRevision,
            )
            release.countDown()
            eventually {
                reattached.drafts.value
                    .getValue(session)
                    .savedRevision == 2L
            }
            assertEquals("newer", stores.getValue(host).read(session))
            val other = owners.forHost(HostProfileId("other"))
            other.load(session)
            eventually { other.drafts.value[session]?.loading == false }
            assertEquals(
                "",
                other.drafts.value
                    .getValue(session)
                    .text,
            )
        } finally {
            release.countDown()
            scope.cancel()
        }
    }

    @Test
    fun removingHostWaitsForWriterAndIsRetriable() =
        runBlocking {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val host = HostProfileId("host")
            val other = HostProfileId("other")
            val second = PiSessionId("second")
            val stores = mapOf(host to InMemoryDraftPersistence(), other to InMemoryDraftPersistence())
            stores.getValue(host).write(second, "another draft")
            stores.getValue(other).write(session, "untouched")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val owners =
                    DraftOwners(scope, Dispatchers.IO) { id ->
                        val memory = stores.getValue(id)
                        object : DraftPersistence by memory {
                            override fun write(
                                session: PiSessionId,
                                text: String,
                            ) {
                                started.countDown()
                                check(release.await(5, TimeUnit.SECONDS))
                                memory.write(session, text)
                            }
                        }
                    }
                val controller = owners.forHost(host)
                controller.load(session)
                eventually { controller.drafts.value[session]?.loading == false }
                controller.edit(session, "in flight")
                check(started.await(5, TimeUnit.SECONDS))
                val removal = launch(Dispatchers.Default) { owners.removeHost(host) }
                eventually { runCatching { owners.forHost(host) }.isFailure }
                assertFalse(removal.isCompleted)
                removal.cancel()
                removal.join()
                release.countDown()
                owners.removeHost(host)
                owners.removeHost(host)
                assertEquals(null, stores.getValue(host).read(session))
                assertEquals(null, stores.getValue(host).read(second))
                assertEquals("untouched", stores.getValue(other).read(session))
                assertTrue(runCatching { controller.edit(session, "late") }.isFailure)
                val replacement = owners.forHost(host)
                replacement.load(session)
                eventually { replacement.drafts.value[session]?.loading == false }
                assertEquals(
                    "",
                    replacement.drafts.value
                        .getValue(session)
                        .text,
                )
                replacement.edit(session, "new identity")
                eventually { stores.getValue(host).read(session) == "new identity" }
            } finally {
                release.countDown()
                scope.cancel()
            }
        }

    @Test
    fun failuresRequireExplicitRetry() {
        val memory = InMemoryDraftPersistence().apply { write(session, "stored") }
        val failRead = AtomicBoolean(true)
        val failWrite = AtomicBoolean(false)
        val store =
            object : DraftPersistence by memory {
                override fun read(session: PiSessionId): String? {
                    if (failRead.get()) throw IllegalStateException("read failed")
                    return memory.read(session)
                }

                override fun write(
                    session: PiSessionId,
                    text: String,
                ) {
                    if (failWrite.get()) throw IllegalStateException("write failed")
                    memory.write(session, text)
                }
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = DraftController(store, scope, Dispatchers.IO)
            controller.load(session)
            eventually { controller.drafts.value[session]?.error != null }
            assertFalse(controller.edit(session, "blocked"))
            failRead.set(false)
            controller.load(session)
            assertNotNull(
                controller.drafts.value
                    .getValue(session)
                    .error,
            )
            controller.retry(session)
            eventually { controller.drafts.value[session]?.loading == false }
            assertEquals(
                "stored",
                controller.drafts.value
                    .getValue(session)
                    .text,
            )
            failWrite.set(true)
            controller.edit(session, "first")
            eventually { controller.drafts.value[session]?.error != null }
            failWrite.set(false)
            assertTrue(controller.edit(session, "latest"))
            assertEquals("stored", memory.read(session))
            assertNotNull(
                controller.drafts.value
                    .getValue(session)
                    .error,
            )
            controller.retry(session)
            eventually { memory.read(session) == "latest" }
        } finally {
            scope.cancel()
        }
    }
}
