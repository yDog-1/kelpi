package jp.ydog.kelpi.session

import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.kelpi.session.ForegroundConnection.Command
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class CoreInventorySmokeTest {
    /**
     * Run with docs/evidence/163/run-app-core-smoke.sh, which sets KELPI_163_CORE inside the private Core namespace.
     */
    @Test
    fun removesFinishedRowsWhileConnectedAndRefreshesInventoryOnReconnect() =
        runBlocking {
            val executable = System.getenv("KELPI_163_CORE")
            assumeTrue("Opt in with KELPI_163_CORE in a disposable Core namespace", executable != null)
            val core = Path.of(checkNotNull(executable)).toRealPath()
            val runtime = Path.of(checkNotNull(System.getenv("XDG_RUNTIME_DIR"))).toRealPath()
            val sessionName = core.parent.fileName.toString()
            val interfaces = Files.readAllLines(Path.of("/proc/net/dev")).drop(2).map { it.substringBefore(':').trim() }
            check(
                interfaces == listOf("lo") && core.fileName.toString() == "hc" &&
                    sessionName.startsWith("k163.") && runtime == core.parent.resolve("run") &&
                    System.getenv("HC_SESSION") == sessionName,
            ) { "Run only against the private evidence/163 Core" }

            withTimeout(25_000) {
                val controlTransport = CoreProcess(core)
                try {
                    val control = HerdrSession.connect(controlTransport, framed = true)
                    try {
                        val before = DocSetRpc.set(control, "herdr-app", document("Before disconnect"), 0uL)
                        val live =
                            TerminalRunRpc
                                .run(control, argv = Optional.Value(listOf("sleep", "45")), wait = Optional.Value(false))
                                .address
                        val observer = CoreProcess(core)
                        withApp({ observer }) { app ->
                            app.layout.first { it.current && it.spaceName() == "Before disconnect" }
                            assertEquals(listOf(live), app.sessions.value.map { it.terminal.id.value })

                            val second =
                                TerminalRunRpc
                                    .run(
                                        control,
                                        argv = Optional.Value(listOf("sleep", "45")),
                                        keep = Optional.Value(true),
                                        wait = Optional.Value(false),
                                    ).address
                            app.sessions.first { rows -> rows.map { it.terminal.id.value }.toSet() == setOf(live, second) }
                            TerminalKillRpc.kill(control, second)
                            app.sessions.first { rows -> rows.map { it.terminal.id.value } == listOf(live) }
                            assertEquals(InventoryFreshness.CURRENT, app.inventoryFreshness.value)

                            observer.close()
                            app.inventoryFreshness.first { it == InventoryFreshness.STALE }
                            val stale = app.layout.first { !it.current }
                            assertEquals("Before disconnect", stale.spaceName())
                            assertEquals(listOf(live), app.sessions.value.map { it.terminal.id.value })
                        }

                        TerminalKillRpc.kill(control, live)
                        DocSetRpc.set(control, "herdr-app", document("After reconnect"), before.version)
                        withApp({ CoreProcess(core) }) { app ->
                            app.layout.first { it.current && it.spaceName() == "After reconnect" }
                            assertEquals(InventoryFreshness.CURRENT, app.inventoryFreshness.value)
                            assertEquals(emptyList<SessionOption>(), app.sessions.value)
                        }
                    } finally {
                        withContext(NonCancellable) { control.close() }
                    }
                } finally {
                    controlTransport.close()
                }
            }
        }

    private suspend fun withApp(
        open: () -> CoreProcess,
        use: suspend (SessionClient) -> Unit,
    ) {
        val connection =
            savedHostCoreConnection { command ->
                check(command == Command.CORE) { "Only Core is available in the smoke test: $command" }
                open()
            }
        connection.withCore { connected ->
            coroutineScope {
                try {
                    use(connected.sessions(this))
                } finally {
                    coroutineContext.cancelChildren()
                }
            }
        }
    }

    private fun LayoutState.spaceName(): String? = snapshot?.spaces?.singleOrNull()?.name

    private fun document(name: String) = Json.parseToJsonElement("""{"spaces":[{"id":"work","name":"$name","tabs":[]}]}""")

    private class CoreProcess(
        executable: Path,
    ) : ByteStreamTransport {
        private val process = ProcessBuilder(executable.toString(), "connect").redirectError(ProcessBuilder.Redirect.INHERIT).start()

        override suspend fun read(
            destination: ByteArray,
            offset: Int,
            length: Int,
        ): Int = withContext(Dispatchers.IO) { process.inputStream.read(destination, offset, length) }

        override suspend fun write(
            source: ByteArray,
            offset: Int,
            length: Int,
        ): Int =
            withContext(Dispatchers.IO) {
                process.outputStream.write(source, offset, length)
                process.outputStream.flush()
                length
            }

        override fun close() {
            process.destroyForcibly()
        }
    }
}
