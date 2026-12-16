package jp.ydog.kelpi.k02

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.kelpi.hoststorage.EncryptedSshKey
import jp.ydog.kelpi.hoststorage.HostProfile
import jp.ydog.kelpi.hoststorage.HostProfileStore
import jp.ydog.kelpi.hoststorage.SavedHostOpenException
import jp.ydog.kelpi.hoststorage.SavedHostSsh
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.Socket
import java.util.Base64
import java.util.UUID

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
            val phase = required("phase")
            when (phase) {
                "save" -> save(id)
                "trusted" -> runBlocking { trusted(id) }
                "changed", "sweep" -> runBlocking { changed(id) }
                "cancel" -> runBlocking { cancelOpen(id) }
                "deadline" -> runBlocking { deadlineOpen(id) }
                "seed" -> runBlocking { seedOrphan(id) }
                else -> error("Unknown phase")
            }
            result.putString("result", "K02_${phase.uppercase()}_PASS")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("failure", failure.javaClass.name)
            if (failure is SavedHostOpenException) result.putString("reason", failure.reason.name)
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private suspend fun trusted(id: UUID) {
        val transport = SavedHostSsh(targetContext).open(id, listOf(required("command")))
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
    }

    private suspend fun changed(id: UUID) {
        try {
            SavedHostSsh(targetContext).open(id, listOf(required("command"))).close()
            error("Unexpected SSH connection")
        } catch (rejected: SavedHostOpenException) {
            check(rejected.reason == SavedHostOpenException.Reason.HOST_KEY_CHANGED) {
                "Unexpected open reason: ${rejected.reason}"
            }
        }
    }

    private suspend fun cancelOpen(id: UUID) = coroutineScope {
        control().use { control ->
            val command = listOf(required("command"))
            val job = launch(Dispatchers.IO) {
                SavedHostSsh(targetContext).open(id, command).close()
                error("Unexpected SSH connection")
            }
            check(control.getInputStream().read() == 'C'.code)
            check(job.isActive)
            withTimeout(5_000) { job.cancelAndJoin() }
            check(job.isCompleted && job.isCancelled)
            control.getOutputStream().write('J'.code)
            // Do not finish instrumentation until the peer has independently observed the close.
            check(control.getInputStream().read() == 'A'.code)
        }
    }

    private suspend fun deadlineOpen(id: UUID) = coroutineScope {
        control().use { control ->
            val started = SystemClock.elapsedRealtime()
            val job = launch(Dispatchers.IO) {
                try {
                    SavedHostSsh(targetContext).open(id, listOf(required("command"))).close()
                    error("Unexpected SSH connection")
                } catch (expired: SavedHostOpenException) {
                    check(expired.reason == SavedHostOpenException.Reason.OPEN_TIMEOUT)
                    check(SystemClock.elapsedRealtime() - started >= SshExecConfig.DEFAULT_CONNECT_TIMEOUT_MILLIS)
                }
            }
            check(control.getInputStream().read() == 'C'.code)
            check(job.isActive)
            withTimeout(30_000) { job.join() }
            check(job.isCompleted && !job.isCancelled)
            control.getOutputStream().write('J'.code)
            check(control.getInputStream().read() == 'A'.code)
        }
    }

    private suspend fun seedOrphan(id: UUID) {
        val context = currentCoroutineContext()
        control().use { control ->
            val directory = targetContext.noBackupFilesDir.toPath().resolve("saved-ssh-keys-v1")
            val profile = checkNotNull(HostProfileStore(targetContext).load(id))
            EncryptedSshKey.withKeyFiles(directory, profile::privateKey, context::ensureActive) {
                control.getOutputStream().write("${Process.myPid()}\n".toByteArray(Charsets.US_ASCII))
                control.getInputStream().read()
                error("Probe exited without force-stop")
            }
        }
    }

    private fun control(): Socket = Socket("127.0.0.1", required("controlPort").toInt()).apply {
        soTimeout = 30_000
    }

    private fun save(id: UUID) {
        val store = HostProfileStore(targetContext)
        check(store.load(id) == null)
        val pin = Base64.getDecoder().decode(required("hostKey"))
        val key =
            Socket("127.0.0.1", required("keyPort").toInt()).use {
                it.soTimeout = 10_000
                it.getInputStream().readBytes()
            }
        try {
            store.save(id, HostProfile("127.0.0.1", required("port").toInt(), required("user"), pin, key))
        } finally {
            key.fill(0)
            pin.fill(0)
        }
    }

    private fun required(name: String): String = requireNotNull(args.getString(name)) { "Missing $name" }
}
