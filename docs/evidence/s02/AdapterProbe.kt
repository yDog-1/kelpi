package probe

import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.kelpi.pi.PiSessionClient
import jp.ydog.kelpi.pi.PiSshEndpoint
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
    val outcome = withTimeout(30_000) {
        client.send(session, RequestId("s02-probe"), "Respond with the synthetic fixture response.")
    }
    if (mode in listOf("lost-ack", "mismatch", "mutation")) {
        check(outcome == SendOutcome.Unknown) { "unconfirmed submission returned $outcome" }
    } else {
        check(outcome == SendOutcome.Accepted) { "expected acceptance, got $outcome" }
    }
    if (mode == "complete" || mode == "collision") {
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
        println("PASS collision: concurrent same-text terminal input did not settle the Kelpi request")
        return@runBlocking
    }
    if (mode != "complete") {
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
        client.reconnect()
        check(client.currentRun.value is ChatRun.Settled) { "verified status did not settle the original run" }
    }
    val settled = withTimeout(30_000) { client.currentRun.first { it is ChatRun.Settled } }
    check(settled?.text?.value == "synthetic loopback response")
    println("PASS $mode: real Kotlin adapter returned $outcome and settled full response")
}

private suspend fun awaitFile(path: Path) = withTimeout(30_000) {
    while (!Files.exists(path)) delay(100)
}
