package jp.ydog.kelpi.a02

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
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
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class ProbeInstrumentation : Instrumentation() {
    private lateinit var args: Bundle

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        args = arguments
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val key = File(context.filesDir, "client_key")
        try {
            runBlocking {
                withTimeout(30_000) {
                    val host = required("host")
                    val port = required("port").toInt()
                    val trusted = parseKey("hostKey")
                    val phase = required("phase")
                    check(phase == "trusted" || phase == "changed") { "phase must be trusted or changed" }
                    check(key.isFile) { "Missing private test key" }
                    fun config(pin: SshHostKey): SshExecConfig {
                        val store = InMemorySshHostKeyStore().apply { record(host, port, pin) }
                        return SshExecConfig(
                            host = host, port = port, user = required("user"),
                            credentials = SshCredentials.KeyFiles(listOf(key.toPath())),
                            hostKeys = SshHostKeyVerification(store),
                            remoteCommand = listOf(required("command")),
                        )
                    }
                    if (phase == "trusted") {
                        val transport = SshExecTransport.open(config(trusted))
                        try {
                            val session = HerdrSession.connect(transport, framed = true)
                            try {
                                val expected = required("terminal")
                                check(TerminalListRpc.list(session).terminals.any { it.address == expected }) {
                                    "Expected fixture terminal not returned"
                                }
                            } finally {
                                session.close()
                            }
                        } finally {
                            transport.close()
                        }
                    } else {
                        val changed = parseKey("changedHostKey")
                        check(trusted.algorithm == changed.algorithm && trusted != changed) { "Changed key must be distinct and use the same algorithm" }
                        try {
                            SshExecTransport.open(config(trusted)).close()
                            error("Changed host key unexpectedly accepted")
                        } catch (rejected: SshTransportException.HostKeyRejected) {
                            check(rejected.reason == SshTransportException.HostKeyRejected.Reason.CHANGED)
                            check(rejected.fingerprint == changed.fingerprint) { "Rejected key was not the expected changed fixture key" }
                        }
                    }
                }
            }
            check(key.delete()) { "Could not delete private test key" }
            result.putString("result", "A02_${required("phase").uppercase()}_PASS")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            if (key.exists() && !key.delete()) result.putString("cleanupFailure", "Could not delete private test key")
            result.putString("failure", failure.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun required(name: String): String = requireNotNull(args.getString(name)) { "Missing $name" }
    private fun parseKey(name: String): SshHostKey = SshHostKey.fromBlob(Base64.getDecoder().decode(required(name)))
}
