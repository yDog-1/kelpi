package jp.ydog.kelpi.k02

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.net.Socket
import java.util.Base64
import java.util.UUID
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.hoststorage.HostProfileStore
import kotlinx.coroutines.runBlocking

class ProbeInstrumentation : Instrumentation() {
    private lateinit var args: Bundle

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        args = arguments
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            val id = UUID.fromString(required("id"))
            val store = HostProfileStore(targetContext)
            when (val phase = required("phase")) {
                "save" -> {
                    check(store.load(id) == null)
                    val key = Socket("127.0.0.1", required("keyPort").toInt()).use { it.getInputStream().readBytes() }
                    val pin = Base64.getDecoder().decode(required("hostKey"))
                    try {
                        store.save(id, HostProfile("127.0.0.1", required("port").toInt(), required("user"), pin, key))
                    } finally {
                        key.fill(0)
                        pin.fill(0)
                    }
                }
                "trusted", "changed" -> runBlocking {
                    val opener = SavedHostSsh(store)
                    if (phase == "trusted") {
                        val transport = opener.open(id, required("command"))
                        try {
                            val session = HerdrSession.connect(transport, framed = true)
                            try {
                                check(TerminalListRpc.list(session).terminals.any { it.address == required("terminal") })
                            } finally {
                                session.close()
                            }
                        } finally {
                            transport.close()
                        }
                    } else {
                        val changed = SshHostKey.fromBlob(Base64.getDecoder().decode(required("changedHostKey")))
                        try {
                            opener.open(id, required("command")).close()
                            error("Changed key accepted")
                        } catch (rejected: SshTransportException.HostKeyRejected) {
                            check(rejected.reason == SshTransportException.HostKeyRejected.Reason.CHANGED)
                            check(rejected.fingerprint == changed.fingerprint)
                        }
                    }
                }
                else -> error("Unknown phase")
            }
            result.putString("result", "K02_${required("phase").uppercase()}_PASS")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("failure", failure.javaClass.name)
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun required(name: String): String = requireNotNull(args.getString(name)) { "Missing $name" }
}
