package jp.ydog.kelpi.session

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreInventoryAdapterTest {
    @Test
    fun failedListRetainsRowsUntilSuccessfulOmission() =
        runBlocking {
            withTimeout(8_000) {
                coroutineScope {
                    val peer = FramedPeer()
                    val session = peer.connect()
                    val states = Channel<CoreInventory>(Channel.UNLIMITED)
                    val job = launch { observeCoreInventory(session).collect { states.send(it) } }

                    suspend fun await(predicate: (CoreInventory) -> Boolean): CoreInventory {
                        while (true) {
                            val state = states.receive()
                            if (predicate(state)) return state
                        }
                    }
                    try {
                        peer.subscribe()
                        peer.initial(inventory(terminal("t1"), terminal("t2")), document("Work", "t1"))
                        val initial = await { it.freshness == InventoryFreshness.CURRENT && it.layout.current }
                        assertEquals(listOf("t1", "t2"), initial.addresses())
                        assertEquals(
                            "Work",
                            initial.layout.snapshot
                                ?.spaces
                                ?.single()
                                ?.name,
                        )

                        peer.event("removed", """"terminal":"t1","data":{}""")
                        peer.error(peer.request(LIST))
                        val stale = await { it.freshness == InventoryFreshness.STALE }
                        assertEquals(listOf("t1", "t2"), stale.addresses())
                        assertEquals(
                            "Work",
                            stale.layout.snapshot
                                ?.spaces
                                ?.single()
                                ?.name,
                        )
                        assertFalse(stale.layout.current)

                        peer.result(peer.request(LIST), inventory(terminal("t2")))
                        val refreshed = await { it.freshness == InventoryFreshness.CURRENT && it.addresses() == listOf("t2") }
                        assertTrue(refreshed.layout.current)
                        assertEquals(
                            "Work",
                            refreshed.layout.snapshot
                                ?.spaces
                                ?.single()
                                ?.name,
                        )
                    } finally {
                        session.close()
                        job.cancelAndJoin()
                    }
                }
            }
        }

    @Test
    fun replacementSessionReadsNewInventoryAndLayout() =
        runBlocking {
            withTimeout(8_000) {
                coroutineScope {
                    suspend fun readSession(
                        peer: FramedPeer,
                        name: String,
                        address: String,
                    ): CoreInventory {
                        val session = peer.connect()
                        val states = Channel<CoreInventory>(Channel.UNLIMITED)
                        val job = launch { observeCoreInventory(session).collect { states.send(it) } }
                        try {
                            peer.subscribe()
                            peer.initial(inventory(terminal(address)), document(name, address))
                            while (true) {
                                val state = states.receive()
                                if (state.freshness == InventoryFreshness.CURRENT && state.layout.current) return state
                            }
                        } finally {
                            session.close()
                            job.cancelAndJoin()
                        }
                    }
                    val before = readSession(FramedPeer(), "Before", "old")
                    val after = readSession(FramedPeer(), "After", "new")
                    assertEquals(listOf("old"), before.addresses())
                    assertEquals(
                        "Before",
                        before.layout.snapshot
                            ?.spaces
                            ?.single()
                            ?.name,
                    )
                    assertEquals(listOf("new"), after.addresses())
                    assertEquals(
                        "After",
                        after.layout.snapshot
                            ?.spaces
                            ?.single()
                            ?.name,
                    )
                }
            }
        }
}

private fun CoreInventory.addresses(): List<String>? = targets?.map { it.id.value }
