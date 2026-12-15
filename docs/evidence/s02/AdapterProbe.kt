package probe

import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.kelpi.pi.PiSessionClient
import jp.ydog.kelpi.pi.PiSshEndpoint
import jp.ydog.kelpi.pi.discoverPiAttachment
import jp.ydog.kelpi.session.BranchLeafId
import jp.ydog.kelpi.session.ChatRun
import jp.ydog.kelpi.session.LiveSession
import jp.ydog.kelpi.session.PiProcess
import jp.ydog.kelpi.session.PiSessionId
import jp.ydog.kelpi.session.RequestId
import jp.ydog.kelpi.session.SendOutcome
import jp.ydog.kelpi.session.TerminalId
import jp.ydog.kelpi.session.TerminalTarget
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

fun main(args: Array<String>) = runBlocking {
    val root = Path.of(args[0])
    val session =
        LiveSession(
            terminal = TerminalTarget(TerminalId(args[9])),
            process = PiProcess(args[4].toInt(), args[5]),
            session = PiSessionId(args[6]),
            leaf = BranchLeafId(args[7]),
        )
    val endpoint =
        PiSshEndpoint(
            host = "127.0.0.1",
            port = args[1].toInt(),
            user = args[2],
            credentials = SshCredentials.KeyFiles(listOf(root.resolve("client"))),
            hostKey = SshHostKey.fromBlob(Base64.getDecoder().decode(args[3])),
            helper = "proxy",
            session = session,
        )
    val client = PiSessionClient(endpoint, this)
    check(client.sessions.value.single().terminal.id.value == args[9])
    check(client.sessions.value.single().chat == session)
    val mode = args[8]
    val prompt = "Respond with the synthetic fixture response."
    val outcome = withTimeout(30_000) { client.send(session, RequestId("s02-probe"), prompt) }
    if (mode in listOf("lost-ack", "mismatch", "mutation")) {
        check(outcome == SendOutcome.Unknown) { "unconfirmed submission returned $outcome" }
    } else {
        check(outcome == SendOutcome.Accepted) { "expected acceptance, got $outcome" }
    }
    if (mode in listOf("complete", "collision", "reattach", "peer-moved")) {
        withTimeout(30_000) {
            client.currentRun.first { it is ChatRun.Receiving && it.text.value == "synthetic " }
        }
    } else {
        val interrupted = withTimeout(30_000) { client.currentRun.first { it is ChatRun.Interrupted } }
        val expected = if (mode == "midstream") "synthetic " else ""
        check(interrupted?.text?.value == expected) { "interrupted text: ${interrupted?.text?.value}" }
    }
    Files.createFile(root.resolve("partial"))
    if (mode == "collision") {
        val interrupted = withTimeout(30_000) { client.currentRun.first { it is ChatRun.Interrupted } }
        check(interrupted?.text?.value == "synthetic ")
        Files.createFile(root.resolve("collision-interrupted"))
        awaitFile(root.resolve("settled"))
        client.reconnect()
        check(client.currentRun.value == interrupted) { "same-text terminal input was attributed to Kelpi" }
        val rediscovered = discoverPiAttachment(session.terminal, endpoint::open)
        val fresh = PiSessionClient(rediscovered, this, endpoint::open)
        check(fresh.send(rediscovered.session, RequestId("after-collision"), prompt) is SendOutcome.Rejected) {
            "fresh attachment bypassed an unconfirmed bridge run"
        }
        println("PASS collision: concurrent same-text terminal input did not settle the Kelpi request")
        return@runBlocking
    }
    if (mode !in listOf("complete", "reattach", "peer-moved")) {
        awaitFile(root.resolve("settled"))
        if (mode == "mutation") {
            val interrupted = client.currentRun.value as ChatRun.Interrupted
            client.reconnect()
            check(client.currentRun.value == interrupted) { "accepted a mutated prompt" }
            println("PASS mutation: Pi hook replaced the token; outcome stayed unknown")
            return@runBlocking
        }
        if (mode == "mismatch") {
            val interrupted = client.currentRun.value as ChatRun.Interrupted
            val faultFile = root.resolve("status-fault")
            val faults = listOf("request", "token", "accepted-leaf", "pid", "start-ticks", "session", "legacy", "malformed", "duplicate-key")
            for (fault in faults) {
                Files.writeString(faultFile, fault)
                client.reconnect()
                check(Files.exists(root.resolve("served-$fault"))) { "helper did not serve $fault" }
                check(client.currentRun.value == interrupted) { "$fault changed the interrupted run" }
            }
            Files.delete(faultFile)
            Files.createFile(root.resolve("faults-checked"))
            awaitFile(root.resolve("branch-moved"))
            client.reconnect()
            check(client.currentRun.value == interrupted) { "recovered from a different Pi branch" }
            println("PASS mismatch: nine invalid replies and a real branch change left the run interrupted")
            return@runBlocking
        }
        check(client.send(session, RequestId("before-reconnect"), prompt) is SendOutcome.Rejected) {
            "sent another prompt before recovering the interrupted run"
        }
        client.reconnect()
        check(client.currentRun.value is ChatRun.Settled) { "verified status did not settle the original run" }
    }
    val settled = withTimeout(30_000) { client.currentRun.first { it is ChatRun.Settled } }
    check(settled?.text?.value == "synthetic loopback response")
    println("PASS $mode: real Kotlin adapter returned $outcome and settled full response")
    val cursor = checkNotNull(client.sessions.value.single().chat)
    val nextClient = when (mode) {
        "reattach" -> {
            val rediscovered = discoverPiAttachment(session.terminal, endpoint::open)
            check(rediscovered.session == cursor)
            PiSessionClient(rediscovered, this, endpoint::open)
        }
        "peer-moved" -> {
            Files.createFile(root.resolve("first-confirmed"))
            awaitFile(root.resolve("peer-finished"))
            check(client.send(cursor, RequestId("stale-action"), prompt) == SendOutcome.Stale)
            val refreshed = checkNotNull(client.sessions.value.single().chat)
            check(refreshed.leaf != cursor.leaf) { "stale Send did not refresh the peer's current branch" }
            check(refreshed.copy(leaf = cursor.leaf) == cursor)
            Files.createFile(root.resolve("stale-refused"))
            awaitFile(root.resolve("send-again"))
            client
        }
        else -> return@runBlocking
    }
    val ready = checkNotNull(nextClient.sessions.value.single().chat)
    val followUp = nextClient.send(ready, RequestId("explicit-follow-up"), prompt)
    check(followUp == SendOutcome.Accepted) { "explicit Send after $mode was $followUp" }
    val final = withTimeout(30_000) { nextClient.currentRun.first { it is ChatRun.Settled } }
    check(final?.text?.value == "synthetic loopback response")
    println("PASS $mode: another explicit Send settled in the selected Pi")
}

private suspend fun awaitFile(path: Path) = withTimeout(30_000) {
    while (!Files.exists(path)) delay(100)
}
