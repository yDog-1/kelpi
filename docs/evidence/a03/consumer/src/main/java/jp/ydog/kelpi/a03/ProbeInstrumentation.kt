package jp.ydog.kelpi.a03

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import java.io.File
import java.util.Base64
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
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
                        for (i in 1..2) {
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
                            sessions.add(HerdrSession.connect(transport, framed = true))
                        }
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
                    } finally {
                        sessions.asReversed().forEach { it.close() }
                        transports.asReversed().forEach { it.close() }
                    }
                }
            }
            activity.finish()
            result.putString("result", "A03_ORIGINAL_SESSIONS_PASS")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            android.util.Log.e("KelpiA03", "Probe failed", failure)
            result.putString("failure", failure.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            keys.forEach { it.delete() }
        }
    }

    private fun required(name: String): String = requireNotNull(args.getString(name)) { "Missing $name" }
}
