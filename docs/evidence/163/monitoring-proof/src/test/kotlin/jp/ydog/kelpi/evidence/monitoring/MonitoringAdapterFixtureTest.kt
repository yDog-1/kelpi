package jp.ydog.kelpi.evidence.monitoring

import jp.ydog.herdr.kt.compat.herdrapp.DocumentSource
import jp.ydog.herdr.kt.compat.herdrapp.LayoutNode
import jp.ydog.herdr.kt.compat.herdrapp.LayoutWatchSource
import jp.ydog.herdr.kt.rpc.generated.ServerStatusRpc
import jp.ydog.herdr.kt.session.HerdrSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MonitoringAdapterFixtureTest {
    @Test
    fun initialFailureIsUnknownAndRetryIsAuthoritative() = scenario {
        val peer = open()
        val pending = mutableSetOf(LIST, DOCUMENT)
        repeat(2) {
            val request = peer.request()
            assertTrue(pending.remove(request.method))
            if (request.method == LIST) peer.error(request) else peer.result(request, documentResult(document("Work", "t1")))
        }
        val failed = await { it.terminals is LayoutWatchSource.Failed && it.document is LayoutWatchSource.Fresh }
        assertNull(assertIs<LayoutWatchSource.Failed<*>>(failed.terminals).lastKnown)
        assertNull(failed.layout)
        assertFalse(failed.current)
        peer.result(peer.request(LIST), inventory())
        assertEquals(emptyList(), await { it.current }.addresses())
    }

    @Test
    fun failedListRetainsLiveRowsButFinishedAndEmptyRemoveThem() = scenario {
        val peer = open()
        peer.initial(inventory(terminal("t1"), terminal("t2", "finished"), terminal("remote/t3")), document("Work", "t1"))
        val before = await { it.current }
        assertEquals(listOf("t1"), before.addresses())
        assertEquals("t1", before.pane()?.terminal?.address)

        peer.event("title", """"terminal":"t1","data":{"title":"Changed"}""")
        peer.error(peer.request(LIST))
        val stale = await { it.terminals is LayoutWatchSource.Failed }
        assertEquals<Any?>(before.terminals, assertIs<LayoutWatchSource.Failed<*>>(stale.terminals).lastKnown)
        assertEquals(before.document, stale.document)
        assertEquals(before.layout, stale.layout)
        assertFalse(stale.current)

        peer.result(peer.request(LIST), inventory(terminal("t1", "finished"), terminal("t2")))
        val finished = await { it.current }
        assertEquals(listOf("t2"), finished.addresses())
        assertEquals("t1", finished.pane()?.address?.value)
        assertNull(finished.pane()?.terminal)
        peer.event("removed", """"terminal":"t2","data":{}""")
        peer.result(peer.request(LIST), inventory())
        assertEquals(emptyList(), await { it.current }.addresses())
    }

    @Test
    fun failedDocumentUsesLastLayoutWithNewRowsAndSuccessfulNullUsesLabels() = scenario {
        val peer = open()
        peer.initial(inventory(terminal("t1")), document("Work", "t1"))
        val before = await { it.current }
        peer.event("doc", """"data":{"name":"herdr-app","version":2}""")
        peer.error(peer.request(DOCUMENT))
        val stale = await { it.document is LayoutWatchSource.Failed }
        assertEquals<Any?>(before.document, assertIs<LayoutWatchSource.Failed<*>>(stale.document).lastKnown)
        assertEquals(before.terminals, stale.terminals)
        assertEquals(before.layout, stale.layout)
        assertFalse(stale.current)

        peer.event("removed", """"terminal":"t1","data":{}""")
        val next = peer.request()
        // If the retry deadline has already fired, keep the document failed until the inventory changes.
        if (next.method == DOCUMENT) {
            peer.error(next)
            peer.result(peer.request(LIST), inventory(terminal("t2")))
        } else {
            assertEquals(LIST, next.method)
            peer.result(next, inventory(terminal("t2")))
        }
        val changed = await { it.addresses() == listOf("t2") }
        assertIs<LayoutWatchSource.Failed<*>>(changed.document)
        assertEquals("Work", changed.layout?.spaces?.single()?.name)
        assertNull(changed.pane()?.terminal)

        peer.result(peer.request(DOCUMENT), documentResult("null"))
        val absent = await { it.current }
        assertEquals(LayoutWatchSource.Fresh(null), absent.document)
        assertEquals(DocumentSource.ABSENT, absent.layout?.source)
        assertEquals(listOf("t2"), absent.layout?.spaces?.single()?.tabs?.single()?.labelOnlyTerminals?.map { it.address })
    }

    @Test
    fun localInvalidationDuringReadIsNotLostAndHeartbeatsDoNotRead() = scenario {
        val peer = open()
        peer.initial(inventory(terminal("t1")), document("Before", "t1"))
        await { it.current }
        peer.notice("heartbeat", """{"seq":0}""")
        assertNull(peer.unexpectedRequest())

        peer.event("doc", """"data":{"name":"herdr-app","version":2}""")
        val pending = peer.request(DOCUMENT)
        peer.event("doc", """"data":{"name":"herdr-app","version":3}""")
        peer.result(pending, documentResult(document("In flight", "t1")))
        peer.result(peer.request(DOCUMENT), documentResult(document("Latest", "t1")))
        val latest = await { it.layout?.spaces?.single()?.name == "Latest" }
        assertTrue(latest.current)
        assertEquals(listOf("t1"), latest.addresses())
    }

    @Test
    fun coreClosingOnlyTheEventChannelLeavesTheSnapshotAndRpcSessionUsable() = scenario {
        val peer = open()
        val session = firstSession()
        peer.initial(inventory(terminal("t1")), document("Work", "t1"))
        val before = await { it.current }
        assertEquals(listOf("t1"), before.addresses())

        peer.closeSubscriptionFromCore()
        val unavailable = receive()
        assertEquals(Feed.UNAVAILABLE, unavailable.feed)
        assertFalse(unavailable.current)
        assertEquals(listOf("t1"), unavailable.addresses())
        assertEquals(before.document, unavailable.document)
        assertEquals(before.layout, unavailable.layout)

        val check = async { ServerStatusRpc.status(session) }
        peer.result(
            peer.request("server.status"),
            """{"core":{"id":"c1","name":"n1"},"version":"0.1.23","pid":42,"uptime_ms":100,"holders":[],"live":1,"finished":0}""",
        )
        val status = check.await()
        assertEquals("0.1.23", status.version)
        assertEquals(42u, status.pid)
        assertFalse(session.isClosed)
    }

    @Test
    fun ownerMarksOldSnapshotStaleWhileReplacementWaitsForClose() = scenario {
        val first = open()
        first.initial(inventory(terminal("old")), document("Old", "old"))
        assertEquals(listOf("old"), await { it.current }.addresses())
        first.event("doc", """"data":{"name":"herdr-app","version":2}""")
        val pending = first.request(DOCUMENT)
        val second = FramedPeer()
        submit(second)
        first.awaitRetirement()
        val retired = lastView()
        assertEquals(Feed.RETIRED, retired.feed)
        assertFalse(retired.current)
        assertEquals(listOf("old"), retired.addresses())
        assertEquals("Old", retired.layout?.spaces?.single()?.name)
        first.acknowledgeRetirement()
        start(second)
        second.initial(inventory(terminal("new")), document("New", "new"))
        assertEquals(listOf("new"), await { it.current }.addresses())
        first.result(pending, documentResult(document("Late old", "old")))
        val check = async { firstSession().call("server.status") }
        first.result(first.request("server.status"), "{}")
        assertEquals(JsonObject(emptyMap()), check.await())

        second.notice("missed", """{"seq":10,"terminals":[${terminal("notice-only")}]}""")
        second.initial(inventory(terminal("another")), document("After missed", "another"))
        while (true) {
            val snapshot = receive()
            assertTrue(snapshot.addresses()?.single() in listOf("new", "another"))
            val name = snapshot.layout?.spaces?.single()?.name
            assertTrue(name in listOf("New", "After missed"))
            if (snapshot.addresses() == listOf("another") && name == "After missed") break
        }
    }

    private fun scenario(block: suspend Scenario.() -> Unit): Unit = runBlocking {
        withTimeout(8_000) {
            coroutineScope {
                val scenario = Scenario(this)
                val monitor = launch {
                    monitorInventory(scenario.sessions.receiveAsFlow()).collect { scenario.states.send(it) }
                }
                try {
                    scenario.block()
                } finally {
                    scenario.close()
                    monitor.cancelAndJoin()
                }
            }
        }
    }

    private class Scenario(scope: CoroutineScope) : CoroutineScope by scope {
        val sessions = Channel<HerdrSession>()
        val states = Channel<InventoryObservation>(Channel.UNLIMITED)
        private var owner: HerdrSession? = null
        private var latest: InventoryObservation? = null
        private val opened = mutableListOf<HerdrSession>()

        suspend fun open(): FramedPeer = FramedPeer().also { peer ->
            submit(peer)
            start(peer)
        }

        suspend fun submit(peer: FramedPeer) {
            val session = peer.connect()
            opened += session
            owner = session
            sessions.send(session)
        }

        suspend fun start(peer: FramedPeer) {
            assertEquals(InventoryLayout(), receive())
            peer.subscribe()
        }

        fun lastView(): InventoryLayout = checkNotNull(latest).forOwner(owner)

        suspend fun receive(): InventoryLayout {
            latest = states.receive()
            return lastView()
        }

        suspend fun await(matches: (InventoryLayout) -> Boolean): InventoryLayout {
            while (true) {
                val snapshot = receive()
                if (matches(snapshot)) return snapshot
            }
        }

        fun firstSession(): HerdrSession = opened.first()

        suspend fun close() {
            opened.forEach { it.close() }
        }
    }
}

private fun InventoryLayout.addresses(): List<String>? =
    (terminals as? LayoutWatchSource.Fresh)?.value?.map { it.address }

private fun InventoryLayout.pane(): LayoutNode.TerminalPane? =
    layout?.spaces?.singleOrNull()?.tabs?.singleOrNull()?.root as? LayoutNode.TerminalPane
