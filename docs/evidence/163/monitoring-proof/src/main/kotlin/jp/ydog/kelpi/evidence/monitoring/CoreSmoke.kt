package jp.ydog.kelpi.evidence.monitoring

import jp.ydog.herdr.kt.compat.herdrapp.LayoutNode
import jp.ydog.herdr.kt.compat.herdrapp.LayoutWatchSource
import jp.ydog.herdr.kt.rpc.generated.DocGetRpc
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

private const val DOC = "herdr-app"

internal fun main(args: Array<String>) = runBlocking {
    val interfaces = Files.readAllLines(Path.of("/proc/net/dev")).drop(2).map { it.substringBefore(':').trim() }
    check(interfaces == listOf("lo")) { "Use run-core-smoke.sh in a private network namespace" }
    val (core, sleep) = args
    val environment = listOf(
        "PATH", "LANG", "HOME", "TMPDIR", "HC_SESSION", "XDG_RUNTIME_DIR", "XDG_STATE_HOME",
        "XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME",
    ).associateWith { checkNotNull(System.getenv(it)) }
    val runtime = Path.of(environment.getValue("XDG_RUNTIME_DIR"))
    check(runtime.isAbsolute && Files.isDirectory(runtime) && environment.getValue("HC_SESSION").startsWith("k163."))
    suspend fun connect(): HerdrSession {
        val transport = LocalProcessTransport.start(
            LocalProcessConfig(executable = core, arguments = listOf("connect"), environment = environment),
        )
        return try {
            HerdrSession.connect(transport, framed = true)
        } catch (failure: Exception) {
            transport.close()
            throw failure
        }
    }

    val sessions = Channel<HerdrSession>()
    val states = Channel<InventoryObservation>(Channel.UNLIMITED)
    val collector = launch { monitorInventory(sessions.receiveAsFlow()).collect { states.send(it) } }
    val opened = mutableListOf<HerdrSession>()
    suspend fun open() = connect().also { opened += it }

    try {
        withTimeout(35_000) {
            val control = open()
            val initial = DocSetRpc.set(control, DOC, doc("Work", "inbox"), 0uL)
            val observer = open()
            sessions.send(observer)
            states.expect(observer, "fresh empty inventory") { it.current && it.addresses() == emptyList<String>() && it.spaceName() == "Work" }
            val target = TerminalRunRpc.run(
                control,
                argv = Optional.Value(listOf(sleep, "45")),
                keep = Optional.Value(true),
                labels = Optional.Value(mapOf("herdr.space" to "work", "herdr.tab" to "inbox")),
                wait = Optional.Value(false),
            ).address
            states.expect(observer, "live terminal in label placement") {
                it.current && it.addresses() == listOf(target) &&
                    it.layout?.spaces?.single()?.tabs?.single()?.labelOnlyTerminals?.singleOrNull()?.address == target
            }
            val moved = doc("Renamed", "archive", target)
            val movedRevision = DocSetRpc.set(control, DOC, moved, initial.version).version
            states.expect(observer, "moved terminal pane") { it.current && it.spaceName() == "Renamed" && it.pane()?.terminal?.address == target }

            TerminalKillRpc.kill(control, target)
            states.expect(observer, "finished terminal excluded from live inventory and pane") {
                it.current && it.addresses() == emptyList<String>() && it.pane()?.address?.value == target && it.pane()?.terminal == null
            }
            check(TerminalListRpc.list(control, all = Optional.Value(true)).terminals.single().state == "finished")
            TerminalRmRpc.rm(control, target)
            check(TerminalListRpc.list(control, all = Optional.Value(true)).terminals.isEmpty())
            println("PASS: control session confirms removal of the finished record")
            check(DocGetRpc.get(control, DOC).let { it.version == movedRevision && it.value == moved })

            observer.close()
            states.expect(observer, "observer disconnect with stale last-good layout") {
                it.feed == Feed.DISCONNECTED && !it.current && it.spaceName() == "Renamed"
            }
            val replacement = TerminalRunRpc.run(
                control,
                argv = Optional.Value(listOf(sleep, "45")),
                wait = Optional.Value(false),
            ).address
            val after = doc("After reconnect", "archive", replacement)
            val afterRevision = DocSetRpc.set(control, DOC, after, movedRevision).version
            val newObserver = open()
            sessions.send(newObserver)
            states.expect(newObserver, "new watcher loading") { it == InventoryLayout() }
            states.expect(newObserver, "new watcher reads intervening document change") {
                it.current && it.addresses() == listOf(replacement) && it.spaceName() == "After reconnect" &&
                    it.pane()?.terminal?.address == replacement
            }
            check(DocGetRpc.get(control, DOC).let { it.version == afterRevision && it.value == after })
        }
    } finally {
        opened.asReversed().forEach { it.close() }
        collector.cancelAndJoin()
    }
}

private suspend fun Channel<InventoryObservation>.expect(
    owner: HerdrSession,
    label: String,
    predicate: (InventoryLayout) -> Boolean,
) {
    withTimeout(7_000) {
        do {
            val matches = predicate(receive().forOwner(owner))
        } while (!matches)
        println("PASS: $label")
    }
}

private fun InventoryLayout.addresses() = (terminals as? LayoutWatchSource.Fresh)?.value?.map { it.address }
private fun InventoryLayout.spaceName() = layout?.spaces?.singleOrNull()?.name
private fun InventoryLayout.pane() = layout?.spaces?.singleOrNull()?.tabs?.singleOrNull()?.root as? LayoutNode.TerminalPane

private fun doc(name: String, tab: String, address: String? = null) = Json.parseToJsonElement(
    """{"spaces":[{"id":"work","name":"$name","tabs":[{"id":"$tab","name":"$tab"${
        if (address == null) "" else """, "root":{"id":"pane","type":"block","content":{"terminal":"$address"}}"""
    }}]}]}""",
)
