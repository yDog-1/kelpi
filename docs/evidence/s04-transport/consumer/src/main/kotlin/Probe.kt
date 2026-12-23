import jp.ydog.herdr.kt.rpc.generated.*
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.LocalProcessConfig
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import jp.ydog.kelpi.session.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

class ProbeEngine : TerminalEngine {
    val output = Channel<String>(Channel.UNLIMITED)
    override fun output(bytes: ByteArray) { output.trySend(bytes.decodeToString()).getOrThrow() }
    override fun remoteResize(cols: UShort, rows: UShort) = Unit
}

suspend fun ProbeEngine.until(marker: String): String = withTimeout(10_000) {
    val text = StringBuilder()
    while (!text.contains(marker)) text.append(output.receive())
    text.toString()
}

fun main() = runBlocking {
    val env = System.getenv()
    val forwarded = env.filterKeys { it in setOf("PATH", "HOME", "HC_SESSION", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "XDG_CACHE_HOME", "XDG_DATA_HOME") }
    val transport = LocalProcessTransport.start(LocalProcessConfig(env.getValue("HERDR_CORE_EXECUTABLE"), listOf("connect"), forwarded))
    val session = HerdrSession.connect(transport, framed = true)
    var address: String? = null
    try {
        val script = "stty -echo; printf '|ready|'; while IFS= read -r line; do printf '|got:%s|' \"\$line\"; if [ \"\$line\" = size ]; then stty size | tr '\\n' ';'; fi; done"
        val run = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sh", "-c", script)))
        address = run.address
        val before = TerminalGetRpc.get(session, run.address)
        val pid = before.pid
        check(before.state == "live" && pid is OptionalNullable.Value && pid.value > 0u)
        val engine = ProbeEngine()
        val owner = TerminalAttachmentOwner(engine, sdkTerminalAttach(session))
        val target = TerminalTarget(TerminalId(run.address))
        val old = owner.attach(target, 80u, 24u)
        val oldReader = launch { old.receive() }
        engine.until("|ready|")
        old.write("first\n".encodeToByteArray())
        engine.until("|got:first|")
        val fresh = owner.attach(target, 80u, 24u)
        oldReader.join()
        val reader = launch { fresh.receive() }
        fresh.viewportResize(91u, 37u)
        val staleSender = if (env["KELPI_PROBE_NEGATIVE_STALE"] == "1") fresh else old
        staleSender.write("stale\n".encodeToByteArray())
        fresh.write("second\n".encodeToByteArray())
        val observed = engine.until("|got:second|")
        check(!observed.contains("|got:stale|")) { "stale input reached terminal: $observed" }
        fresh.write("size\n".encodeToByteArray())
        val size = engine.until("37 91;")
        check(size.contains("|got:size|")) { "resize not observed with size input: $size" }
        println("PASS adapter delivered human input and output, replaced old owner, and resized PTY to 91x37")
        owner.close()
        reader.join()
        fresh.write("closed\n".encodeToByteArray())
        val again = owner.attach(target, 80u, 24u)
        val againReader = launch { again.receive() }
        again.write("after-close\n".encodeToByteArray())
        val afterClose = engine.until("|got:after-close|")
        check(!afterClose.contains("|got:closed|")) { "closed input reached terminal: $afterClose" }
        owner.close()
        againReader.join()
        val after = TerminalGetRpc.get(session, run.address)
        check(after.address == before.address && after.pid == before.pid && after.state == "live")
        println("PASS closed attachment could not send; terminal address and PID unchanged and live")
    } finally {
        address?.let { runCatching { TerminalKillRpc.kill(session, it) } }
        session.close()
    }
}
