package jp.ydog.kelpi.hoststorage

import android.content.Context
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.herdr.kt.transport.ssh.UnknownHostKeyPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.util.OpenSSHPublicKeyUtil
import java.io.IOException
import java.nio.file.Path
import java.util.UUID

internal class SavedHostOpenException(
    val reason: Reason,
) : IOException("Saved SSH open failed (${reason.name})") {
    enum class Reason {
        PROFILE_MISSING,
        PROFILE_INVALID,
        CREDENTIAL_UNAVAILABLE,
        HOST_KEY_UNKNOWN,
        HOST_KEY_CHANGED,
        AUTHENTICATION_FAILED,
        CONNECTION_FAILED,
    }
}

internal class SavedHostSsh(
    private val stagingDirectory: Path,
    private val load: (UUID) -> HostProfile?,
    private val connect: suspend (SshExecConfig) -> ByteStreamTransport = SshExecTransport::open,
) {
    constructor(context: Context) : this(
        context.noBackupFilesDir.toPath().resolve("saved-ssh-keys-v1"),
        HostProfileStore(context)::load,
    )

    /** Opens one exec channel. The caller owns the transport only after a successful return. */
    suspend fun open(
        id: UUID,
        remoteCommand: List<String>,
    ): ByteStreamTransport {
        val command = remoteCommand.toList()
        require(command.isNotEmpty() && command.all { it.isNotEmpty() && '\u0000' !in it }) { "Invalid SSH command" }
        val caller = currentCoroutineContext().job
        var opened: ByteStreamTransport? = null
        try {
            val transport =
                withContext(Dispatchers.IO) {
                    val (target, lease) = prepare(id, caller)
                    lease.use {
                        val config =
                            SshExecConfig(
                                host = target.host,
                                user = target.user,
                                port = target.port,
                                hostKeys = target.hostKeys,
                                credentials = SshCredentials.KeyFiles(listOf(lease.path), lease::passphrase),
                                remoteCommand = command,
                            )
                        caller.ensureActive()
                        // The pinned SDK can leave its worker running on cancellation and lose its result.
                        // Wait off the main thread before wiping the passphrase or removing the file.
                        withContext(NonCancellable) {
                            openTransport(config).also { opened = it }
                        }
                    }
                }
            caller.ensureActive()
            return transport
        } catch (failure: Throwable) {
            opened?.let { transport ->
                withContext(NonCancellable + Dispatchers.IO) { runCatching { transport.close() } }
            }
            if (failure !is Exception) throw failure
            caller.ensureActive()
            if (failure is CancellationException || failure is SavedHostOpenException) throw failure
            throw SavedHostOpenException(SavedHostOpenException.Reason.CREDENTIAL_UNAVAILABLE)
        }
    }

    private fun prepare(
        id: UUID,
        caller: Job,
    ): Pair<SavedTarget, EncryptedSshKey> {
        EncryptedSshKey.prepare(stagingDirectory)
        val profile =
            try {
                load(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                throw SavedHostOpenException(SavedHostOpenException.Reason.PROFILE_INVALID)
            } ?: throw SavedHostOpenException(SavedHostOpenException.Reason.PROFILE_MISSING)
        val target = profile.target()
        caller.ensureActive()
        val pem = profile.privateKey()
        try {
            return target to EncryptedSshKey.stage(stagingDirectory, pem, caller)
        } finally {
            pem.fill(0)
        }
    }

    private suspend fun openTransport(config: SshExecConfig): ByteStreamTransport =
        try {
            connect(config)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (rejected: SshTransportException.HostKeyRejected) {
            val reason =
                when (rejected.reason) {
                    SshTransportException.HostKeyRejected.Reason.CHANGED -> SavedHostOpenException.Reason.HOST_KEY_CHANGED
                    SshTransportException.HostKeyRejected.Reason.UNKNOWN -> SavedHostOpenException.Reason.HOST_KEY_UNKNOWN
                }
            throw SavedHostOpenException(reason)
        } catch (_: SshTransportException.AuthenticationFailed) {
            throw SavedHostOpenException(SavedHostOpenException.Reason.AUTHENTICATION_FAILED)
        } catch (_: Exception) {
            throw SavedHostOpenException(SavedHostOpenException.Reason.CONNECTION_FAILED)
        }
}

private class SavedTarget(
    val host: String,
    val port: Int,
    val user: String,
    val hostKeys: SshHostKeyVerification,
)

private fun HostProfile.target(): SavedTarget =
    try {
        require(host.none { it.isWhitespace() || it.isISOControl() || it in "[]@/\\," })
        require(username.none { it.isWhitespace() || it.isISOControl() || it in "@:" })
        val blob = trustedHostKey()
        OpenSSHPublicKeyUtil.parsePublicKey(blob)
        val pin = SshHostKey.fromBlob(blob)
        val pins = InMemorySshHostKeyStore().apply { record(host, port, pin) }
        SavedTarget(host, port, username, SshHostKeyVerification(pins, UnknownHostKeyPolicy.REJECT))
    } catch (_: Exception) {
        throw SavedHostOpenException(SavedHostOpenException.Reason.PROFILE_INVALID)
    }
