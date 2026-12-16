package jp.ydog.kelpi.hoststorage

import jp.ydog.herdr.kt.transport.ssh.SshCredentials
import jp.ydog.kelpi.keys.SshKey
import org.bouncycastle.asn1.DERNull
import org.bouncycastle.asn1.nist.NISTObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.pkcs.PKCS8EncryptedPrivateKeyInfoBuilder
import org.bouncycastle.pkcs.jcajce.JcePKCSPBEOutputEncryptorBuilder
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

internal class EncryptedSshKey private constructor(
    private val path: Path,
    secret: ByteArray,
    private val checkActive: () -> Unit,
) : AutoCloseable {
    private var secret: ByteArray? = secret

    private fun passphrase(): ByteArray {
        checkActive()
        return checkNotNull(secret)
    }

    override fun close() {
        secret?.fill(0)
        secret = null
        deleteCiphertext(path)
    }

    companion object {
        private val random = SecureRandom()
        private val provider by lazy { BouncyCastleProvider() }
        private val sweptDirectories = mutableSetOf<Path>()
        private val artifactName = Regex("key-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.pem")

        fun withKeyFiles(
            directory: Path,
            privatePem: () -> ByteArray,
            checkActive: () -> Unit,
            load: (SshCredentials.KeyFiles) -> Unit,
        ) {
            checkActive()
            prepare(directory)
            checkActive()
            val pem = privatePem()
            val key =
                try {
                    stage(directory, pem, checkActive)
                } finally {
                    pem.fill(0)
                }
            key.use {
                checkActive()
                load(SshCredentials.KeyFiles(listOf(it.path), it::passphrase))
            }
        }

        // HostProfileStore and the app use one process. Sweep before any open can create a file in this directory.
        private fun prepare(directory: Path) =
            synchronized(sweptDirectories) {
                if (directory !in sweptDirectories) {
                    Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
                    check(Files.isDirectory(directory, NOFOLLOW_LINKS))
                    Files.newDirectoryStream(directory).use { entries ->
                        for (entry in entries) {
                            if (artifactName.matches(entry.fileName.toString()) && Files.isRegularFile(entry, NOFOLLOW_LINKS)) {
                                Files.deleteIfExists(entry)
                            }
                        }
                    }
                    sweptDirectories.add(directory)
                }
            }

        private fun stage(
            directory: Path,
            privatePem: ByteArray,
            checkActive: () -> Unit,
        ): EncryptedSshKey {
            checkActive()
            val der = SshKey.parsePrivatePem(privatePem).encoded
            val seed = ByteArray(32)
            val passphrase = CharArray(seed.size * 2)
            val secret = ByteArray(passphrase.size)
            val file = directory.resolve("key-${UUID.randomUUID()}.pem")
            var created = false
            var leased = false
            try {
                random.nextBytes(seed)
                for (index in passphrase.indices) {
                    val octet = seed[index / 2].toInt() and 0xff
                    val nibble = if (index % 2 == 0) octet shr 4 else octet and 0xf
                    passphrase[index] = "0123456789abcdef"[nibble]
                    secret[index] = passphrase[index].code.toByte()
                }
                val encryptor =
                    JcePKCSPBEOutputEncryptorBuilder(NISTObjectIdentifiers.id_aes256_CBC)
                        .setProvider(provider)
                        .setPRF(AlgorithmIdentifier(PKCSObjectIdentifiers.id_hmacWithSHA256, DERNull.INSTANCE))
                        .setIterationCount(100_000)
                        .setRandom(random)
                        .build(passphrase)
                val encrypted = PKCS8EncryptedPrivateKeyInfoBuilder(PrivateKeyInfo.getInstance(der)).build(encryptor).encoded
                checkActive()
                Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                created = true
                Files.newOutputStream(file, WRITE, NOFOLLOW_LINKS).use { output ->
                    output.write("-----BEGIN ENCRYPTED PRIVATE KEY-----\n".toByteArray(Charsets.US_ASCII))
                    output.write(Base64.getMimeEncoder(64, byteArrayOf(10)).encode(encrypted))
                    output.write("\n-----END ENCRYPTED PRIVATE KEY-----\n".toByteArray(Charsets.US_ASCII))
                }
                return EncryptedSshKey(file, secret, checkActive).also { leased = true }
            } finally {
                der.fill(0)
                seed.fill(0)
                passphrase.fill('\u0000')
                if (!leased) {
                    secret.fill(0)
                    if (created) deleteCiphertext(file)
                }
            }
        }

        private fun deleteCiphertext(file: Path) {
            try {
                Files.deleteIfExists(file)
            } catch (_: IOException) {
                // The passphrase is gone. Leave residual ciphertext for the next process sweep.
            } catch (_: SecurityException) {
            }
        }
    }
}
