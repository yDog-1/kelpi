package jp.ydog.kelpi.hoststorage

import android.content.Context
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshStreamLocalConfig
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.herdr.kt.transport.ssh.UnknownHostKeyPolicy
import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialLease
import jp.ydog.herdr.kt.transport.ssh.resolved.SshCredentialProvider
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeout
import jp.ydog.herdr.kt.transport.ssh.resolved.SshOpenTimeoutException
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshExec
import jp.ydog.herdr.kt.transport.ssh.resolved.openResolvedSshStreamLocal
import jp.ydog.kelpi.session.ForegroundConnection.Command
import jp.ydog.kelpi.session.openVerifiedPiSocket
import jp.ydog.kelpi.session.piSocketVerificationCommand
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
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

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
    private val connectSocket:
        suspend (
            SshStreamLocalConfig,
            List<InetAddress>,
            SshOpenTimeout,
            SshCredentialProvider,
        ) -> ByteStreamTransport = ::openResolvedSshStreamLocal,
    private val connect: suspend (SshExecConfig, List<InetAddress>, SshOpenTimeout, SshCredentialProvider) -> ByteStreamTransport =
        ::openResolvedSshExec,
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
    ): ByteStreamTransport = openExec(id, remoteCommand)

    internal suspend fun openForPiManagement(
        permission: PiManagementPermission,
        remoteCommand: List<String>,
    ): ByteStreamTransport = openExec(permission.profileId, remoteCommand, permission)

    internal suspend fun openPiManagementProbe(
        permission: PiManagementPermission,
        pid: Int,
    ): ByteStreamTransport =
        openVerifiedPiSocket(pid) { command ->
            when (command) {
                is Command.VerifyPiSocketPath -> openForPiManagement(permission, piSocketVerificationCommand(command.pid))
                is Command.PiSocket -> openSocket(permission.profileId, command.path, permission)
                else -> error("unexpected Pi probe command")
            }
        }

    private suspend fun openExec(
        id: UUID,
        remoteCommand: List<String>,
        permission: PiManagementPermission? = null,
    ): ByteStreamTransport {
        val command = remoteCommand.toList()
        require(command.isNotEmpty() && command.all { it.isNotEmpty() && '\u0000' !in it }) { "Invalid SSH command" }
        return openTarget(id, { target ->
            SshExecConfig(
                host = target.host,
                user = target.user,
                port = target.port,
                hostKeys = target.hostKeys,
                credentials = SshCredentials.Password { error("Saved SSH requires a credential provider") },
                remoteCommand = command,
                connectTimeoutMillis = timeoutMillis,
            )
        }, connect, permission)
    }

    suspend fun openSocket(
        id: UUID,
        socketPath: String,
    ): ByteStreamTransport = openSocket(id, socketPath, null)

    private suspend fun openSocket(
        id: UUID,
        socketPath: String,
        permission: PiManagementPermission?,
    ): ByteStreamTransport =
        openTarget(id, { target ->
            SshStreamLocalConfig(
                host = target.host,
                user = target.user,
                port = target.port,
                hostKeys = target.hostKeys,
                credentials = SshCredentials.Password { error("Saved SSH requires a credential provider") },
                socketPath = socketPath,
                connectTimeoutMillis = timeoutMillis,
            )
        }, connectSocket, permission)

    private suspend fun <C> openTarget(
        id: UUID,
        makeConfig: (SavedTarget) -> C,
        opener: suspend (C, List<InetAddress>, SshOpenTimeout, SshCredentialProvider) -> ByteStreamTransport,
        permission: PiManagementPermission? = null,
    ): ByteStreamTransport {
        val snapshot = AtomicReference<HostProfile?>()
        return try {
            val (host, config) =
                withContext(Dispatchers.IO) {
                    val profile = loadProfile(id)
                    if (permission != null && !permission.matches(profile)) throw PiManagementNotAuthorized()
                    val target = profile.target()
                    snapshot.set(profile)
                    target.host to makeConfig(target)
                }
            connectResolved(host, config, snapshot, opener)
        } finally {
            snapshot.set(null)
        }
    }

    private suspend fun <C> connectResolved(
        host: String,
        config: C,
        snapshot: AtomicReference<HostProfile?>,
        opener: suspend (C, List<InetAddress>, SshOpenTimeout, SshCredentialProvider) -> ByteStreamTransport,
    ): ByteStreamTransport {
        val deadline = TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds
        val context = currentCoroutineContext()

        fun checkOpen() {
            context.ensureActive()
            if (deadline.hasPassedNow()) throw SavedHostOpenException(SavedHostOpenException.Reason.OPEN_TIMEOUT)
        }

        fun remainingMillis(): Long {
            checkOpen()
            return (-deadline.elapsedNow()).inWholeMilliseconds.coerceAtLeast(1)
        }

        val provider = SshCredentialProvider { acquireCredentials(stagingDirectory, snapshot, ::checkOpen) }
        return try {
            val addresses = resolver.resolve(host, remainingMillis())
            val transport = opener(config, addresses, SshOpenTimeout(remainingMillis().toInt()), provider)
            // The SDK starts its relative budget on entry. Do not hand off after our DNS-inclusive deadline.
            try {
                checkOpen()
                transport
            } catch (failure: Exception) {
                runCatching { transport.close() }
                throw failure
            }
        } catch (failure: SavedHostOpenException) {
            throw failure
        } catch (_: TimeoutCancellationException) {
            context.ensureActive()
            throw SavedHostOpenException(SavedHostOpenException.Reason.OPEN_TIMEOUT)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            checkOpen()
            val reason =
                when (failure) {
                    is SshOpenTimeoutException -> {
                        SavedHostOpenException.Reason.OPEN_TIMEOUT
                    }

                    is SshTransportException.HostKeyRejected -> {
                        when (failure.reason) {
                            SshTransportException.HostKeyRejected.Reason.CHANGED -> SavedHostOpenException.Reason.HOST_KEY_CHANGED
                            SshTransportException.HostKeyRejected.Reason.UNKNOWN -> SavedHostOpenException.Reason.HOST_KEY_UNKNOWN
                        }
                    }

                    is SshTransportException.AuthenticationFailed -> {
                        // The resolved SDK redacts local credential failures; server authentication failures retain a cause.
                        if (failure.cause == null) {
                            SavedHostOpenException.Reason.CREDENTIAL_UNAVAILABLE
                        } else {
                            SavedHostOpenException.Reason.AUTHENTICATION_FAILED
                        }
                    }

                    else -> {
                        SavedHostOpenException.Reason.CONNECTION_FAILED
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

private fun acquireCredentials(
    directory: Path,
    snapshot: AtomicReference<HostProfile?>,
    checkOpen: () -> Unit,
): SshCredentialLease {
    val profile = checkNotNull(snapshot.getAndSet(null))
    val key = EncryptedSshKey.acquire(directory, profile::privateKey, checkOpen)
    try {
        checkOpen()
        return SshCredentialLease(key.credentials, key::close)
    } catch (failure: Throwable) {
        key.close()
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
