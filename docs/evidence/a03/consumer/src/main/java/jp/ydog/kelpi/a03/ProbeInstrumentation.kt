package jp.ydog.kelpi.a03

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import java.io.File
import java.net.Socket
import java.util.Base64
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.SessionException
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class ProbeActivity : Activity() {
    @Volatile var paused = false

    override fun onPause() {
        super.onPause()
        paused = true
    }
}

class ProbeInstrumentation : Instrumentation() {
    private lateinit var args: Bundle

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        args = arguments
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val keys = (1..2).map { File(context.filesDir, "client_key$it") }
        try {
            val activity = startActivitySync(Intent(targetContext, ProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val power = targetContext.getSystemService(PowerManager::class.java)
            check(power.isInteractive) { "Screen must start on" }
            runBlocking {
                withTimeout(60_000) {
                    val transports = mutableListOf<SshExecTransport>()
                    val sessions = mutableListOf<HerdrSession>()
                    try {
                        suspend fun connect(i: Int): HerdrSession {
                            val host = "10.0.2.2"
                            val port = required("port$i").toInt()
                            val pin = SshHostKey.fromBlob(Base64.getDecoder().decode(required("hostKey$i")))
                            val store = InMemorySshHostKeyStore().apply { record(host, port, pin) }
                            val transport = SshExecTransport.open(SshExecConfig(
                                host = host, port = port, user = required("user$i"),
                                credentials = SshCredentials.KeyFiles(listOf(keys[i - 1].toPath())),
                                hostKeys = SshHostKeyVerification(store), remoteCommand = listOf(required("command$i")),
                            ))
                            transports.add(transport)
                            return HerdrSession.connect(transport, framed = true).also { sessions.add(it) }
                        }
                        for (i in 1..2) connect(i)
                        suspend fun verify(stage: String) {
                            for (i in 1..2) {
                                check(TerminalListRpc.list(sessions[i - 1]).terminals.any { it.address == required("terminal$i") }) {
                                    "$stage endpoint $i did not return its terminal"
                                }
                            }
                            sendStatus(0, Bundle().apply { putString("stage", "$stage: both original sessions returned their terminals") })
                        }
                        verify("foreground")
                        uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close()
                        Thread.sleep(3000)
                        check((activity as ProbeActivity).paused) { "Activity did not pause after Home" }
                        verify("home")
                        uiAutomation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
                        Thread.sleep(3000)
                        check(!power.isInteractive) { "Screen did not turn off" }
                        verify("screen_off")
                        val cut = control("cut")
                        check(cut == "cut:skipped" || (cut.startsWith("cut:") && cut.substringAfter(':').toInt() > 0)) {
                            "proxy did not shut down an active connection: $cut"
                        }
                        sendStatus(0, Bundle().apply { putString("stage", "proxy $cut") })
                        val failed = try {
                            withTimeout(5_000) { TerminalListRpc.list(sessions[0]) }
                            false
                        } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                            throw IllegalStateException("original endpoint 1 timed out instead of failing", timeout)
                        } catch (failure: CancellationException) {
                            throw failure
                        } catch (failure: Exception) {
                            sendStatus(0, Bundle().apply { putString("original_error", failure.stackTraceToString()) })
                            val closed = generateSequence(failure as Throwable?) { it.cause }.any {
                                it is SshTransportException.SessionClosed ||
                                    (it is SessionException && it.message in setOf(
                                        "Session is closed",
                                        "Connection ended or transport returned an invalid read count",
                                    ))
                            }
                            check(closed) { "original endpoint 1 failed for an unrelated reason" }
                            true
                        }
                        check(failed) { "original endpoint 1 unexpectedly succeeded" }
                        sendStatus(0, Bundle().apply { putString("stage", "cut: original endpoint 1 failed") })
                        check(TerminalListRpc.list(sessions[1]).terminals.any { it.address == required("terminal2") }) {
                            "original endpoint 2 failed after endpoint 1 cut"
                        }
                        sendStatus(0, Bundle().apply { putString("stage", "cut: original endpoint 2 succeeded") })
                        check(control("restore") == "ok") { "Controller rejected restore" }
                        sendStatus(0, Bundle().apply { putString("stage", "restore requested") })
                        val fresh = try {
                            withTimeout(10_000) { connect(1) }
                        } catch (failure: SshTransportException.ConnectionFailed) {
                            throw IllegalStateException("fresh endpoint 1 SSH connection failed", failure)
                        }
                        check(TerminalListRpc.list(fresh).terminals.any { it.address == required("terminal1") }) {
                            "fresh endpoint 1 did not return its terminal"
                        }
                        sendStatus(0, Bundle().apply { putString("stage", "restore: fresh endpoint 1 succeeded") })
                    } finally {
                        sessions.asReversed().forEach { it.close() }
                        transports.asReversed().forEach { it.close() }
                    }
                }
            }
            activity.finish()
            result.putString("result", "A03_RECOVERY_PASS")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            android.util.Log.e("KelpiA03", "Probe failed", failure)
            result.putString("failure", failure.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            keys.forEach { it.delete() }
        }
    }

    private fun control(command: String): String =
        Socket("10.0.2.2", required("controlPort").toInt()).use { socket ->
            socket.soTimeout = 5000
            socket.getOutputStream().write("$command\n".toByteArray())
            socket.getInputStream().bufferedReader().readLine()
        }

    private fun required(name: String): String = requireNotNull(args.getString(name)) { "Missing $name" }
}
