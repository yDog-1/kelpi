package jp.ydog.kelpi.k02

import java.util.UUID
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.UnknownHostKeyPolicy
import jp.ydog.kelpi.hoststorage.HostProfileStore

/** Probe-only boundary. It does not establish trust or manage a connection lifecycle. */
class SavedHostSsh(private val store: HostProfileStore) {
    suspend fun open(id: UUID, command: String): SshExecTransport {
        val profile = checkNotNull(store.load(id)) { "Saved profile not found" }
        val pinBytes = profile.trustedHostKey()
        val pin = try {
            SshHostKey.fromBlob(pinBytes)
        } finally {
            pinBytes.fill(0)
        }
        val keys = InMemorySshHostKeyStore().apply { record(profile.host, profile.port, pin) }
        return SshExecTransport.open(
            SshExecConfig(
                host = profile.host,
                port = profile.port,
                user = profile.username,
                credentials = SshCredentials.Pkcs8Key { profile.privateKey() },
                hostKeys = SshHostKeyVerification(keys, UnknownHostKeyPolicy.REJECT),
                remoteCommand = listOf(command),
            ),
        )
    }
}
