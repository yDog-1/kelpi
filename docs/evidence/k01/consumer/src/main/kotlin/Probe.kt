import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import jp.ydog.herdr.kt.transport.ssh.InMemorySshHostKeyStore
import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.herdr.kt.transport.ssh.SshExecConfig
import jp.ydog.herdr.kt.transport.ssh.SshExecTransport
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.herdr.kt.transport.ssh.SshHostKeyVerification
import jp.ydog.herdr.kt.transport.ssh.SshTransportException
import jp.ydog.kelpi.keys.SshKey
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

fun main() = runBlocking {
    withTimeout(120_000) {
        val root = Path.of(System.getenv("K01_ROOT"))
        val host = "127.0.0.1"
        val port = System.getenv("K01_PORT").toInt()
        val user = System.getenv("K01_USER")
        val pin = SshHostKey.fromBlob(Base64.getDecoder().decode(System.getenv("K01_HOST_KEY")))
        val badPin = SshHostKey.fromBlob(Base64.getDecoder().decode(System.getenv("K01_BAD_HOST_KEY")))
        val privatePath = root.resolve("client.pem")
        Files.createFile(privatePath, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        val generated = SshKey.generate()
        val imported = Files.newInputStream(root.resolve("import.pem")).use { SshKey.import(it) }
        val wrong = SshKey.generate()

        suspend fun connect(key: SshKey, hostKey: SshHostKey = pin) {
            Files.write(privatePath, key.privateKeyPem())
            val store = InMemorySshHostKeyStore().apply { record(host, port, hostKey) }
            val config = SshExecConfig(
                host = host, port = port, user = user,
                credentials = SshCredentials.KeyFiles(listOf(privatePath)),
                hostKeys = SshHostKeyVerification(store), remoteCommand = listOf("/bin/true"),
            )
            SshExecTransport.open(config).close()
        }

        Files.writeString(root.resolve("authorized_keys"), generated.authorizedKey + "\n")
        connect(generated)
        try {
            connect(wrong)
            error("Wrong key unexpectedly authenticated")
        } catch (_: SshTransportException.AuthenticationFailed) {
            println("Wrong key rejected")
        }
        try {
            connect(generated, badPin)
            error("Wrong host pin unexpectedly accepted")
        } catch (_: SshTransportException.HostKeyRejected) {
            println("Wrong host pin rejected")
        }
        println("Generated key authenticated")
        Files.writeString(root.resolve("authorized_keys"), imported.authorizedKey + "\n")
        connect(imported)
        println("Imported key authenticated")
    }
}
