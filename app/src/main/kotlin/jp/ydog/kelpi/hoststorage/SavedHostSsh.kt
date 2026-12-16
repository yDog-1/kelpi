package jp.ydog.kelpi.hoststorage

import android.content.Context
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshOpenDeadline
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.herdr.kt.transport.ssh.UnknownHostKeyPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.util.OpenSSHPublicKeyUtil
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class SavedHostOpenException(
    val reason: Reason,
) : IOException(if (reason == Reason.OPEN_TIMEOUT) "Saved SSH open timed out" else "Saved SSH open failed (${reason.name})") {
    enum class Reason {
        PROFILE_MISSING,
        PROFILE_INVALID,
        CREDENTIAL_UNAVAILABLE,
        HOST_KEY_UNKNOWN,
        HOST_KEY_CHANGED,
        AUTHENTICATION_FAILED,
        OPEN_TIMEOUT,
        CONNECTION_FAILED,
    }
}

internal class SavedHostSsh(
    private val stagingDirectory: Path,
    private val load: (UUID) -> HostProfile?,
    private val resolver: HostResolver = hostResolver,
    private val timeoutMillis: Int = SshExecConfig.DEFAULT_CONNECT_TIMEOUT_MILLIS,
    private val connect: suspend (SshExecConfig, List<InetAddress>, SshOpenDeadline) -> ByteStreamTransport =
        SshExecTransport.Companion::openResolved,
) {
    constructor(context: Context) : this(
        context.noBackupFilesDir.toPath().resolve("saved-ssh-keys-v1"),
        HostProfileStore(context)::load,
    )

    /**
     * The caller owns the transport after a successful return. Cancellation or timeout is not
     * confirmation that the remote command did not start.
     */
    suspend fun open(
        id: UUID,
        remoteCommand: List<String>,
    ): ByteStreamTransport {
        val command = remoteCommand.toList()
        require(command.isNotEmpty() && command.all { it.isNotEmpty() && '\u0000' !in it }) { "Invalid SSH command" }
        val credentialFailed = AtomicBoolean()
        val snapshot = AtomicReference<HostProfile?>()
        return try {
            val config =
                withContext(Dispatchers.IO) {
                    val profile = loadProfile(id)
                    val target = profile.target()
                    snapshot.set(profile)
                    SshExecConfig(
                        host = target.host,
                        user = target.user,
                        port = target.port,
                        hostKeys = target.hostKeys,
                        credentials = scopedCredentials(stagingDirectory, snapshot, credentialFailed),
                        remoteCommand = command,
                        connectTimeoutMillis = timeoutMillis,
                    )
                }
            connectResolved(config, credentialFailed)
        } finally {
            snapshot.set(null)
        }
    }

    private suspend fun connectResolved(
        config: SshExecConfig,
        credentialFailed: AtomicBoolean,
    ): ByteStreamTransport {
        val deadline = SshOpenDeadline(timeoutMillis)
        return try {
            val addresses = resolver.resolve(config.host, deadline.remainingMillis())
            deadline.checkActive()
            connect(config, addresses, deadline)
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw SavedHostOpenException(SavedHostOpenException.Reason.OPEN_TIMEOUT)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            val reason =
                when (failure) {
                    is SshTransportException.OpenTimeout -> {
                        SavedHostOpenException.Reason.OPEN_TIMEOUT
                    }

                    is SshTransportException.HostKeyRejected -> {
                        when (failure.reason) {
                            SshTransportException.HostKeyRejected.Reason.CHANGED -> SavedHostOpenException.Reason.HOST_KEY_CHANGED
                            SshTransportException.HostKeyRejected.Reason.UNKNOWN -> SavedHostOpenException.Reason.HOST_KEY_UNKNOWN
                        }
                    }

                    else -> {
                        when {
                            credentialFailed.get() -> SavedHostOpenException.Reason.CREDENTIAL_UNAVAILABLE
                            failure is SshTransportException.AuthenticationFailed -> SavedHostOpenException.Reason.AUTHENTICATION_FAILED
                            else -> SavedHostOpenException.Reason.CONNECTION_FAILED
                        }
                    }
                }
            throw SavedHostOpenException(reason)
        }
    }

    private fun loadProfile(id: UUID): HostProfile =
        try {
            load(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw SavedHostOpenException(SavedHostOpenException.Reason.PROFILE_INVALID)
        } ?: throw SavedHostOpenException(SavedHostOpenException.Reason.PROFILE_MISSING)
}

private fun scopedCredentials(
    directory: Path,
    snapshot: AtomicReference<HostProfile?>,
    credentialFailed: AtomicBoolean,
): SshCredentials.ScopedKeyFiles =
    SshCredentials.ScopedKeyFiles { checkActive, load ->
        val profile = checkNotNull(snapshot.getAndSet(null))
        try {
            EncryptedSshKey.withKeyFiles(directory, profile::privateKey, checkActive, load)
        } catch (failure: Exception) {
            // The SDK also reports local key-loading failures as authentication failures.
            if (failure !is CancellationException && failure !is SshTransportException.OpenTimeout) credentialFailed.set(true)
            throw failure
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
