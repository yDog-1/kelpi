package jp.ydog.kelpi.hoststorage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A profile is created only after the caller has explicitly trusted the host key. */
class HostProfile(
    val host: String,
    val port: Int,
    val username: String,
    trustedHostKey: ByteArray,
    privateKey: ByteArray,
) {
    private val pin = trustedHostKey.copyOf()
    private val credential = privateKey.copyOf()

    init {
        require(host.isNotBlank() && host.length <= 1024)
        require(port in 1..65535)
        require(username.isNotBlank() && username.length <= 1024)
        require(pin.isNotEmpty() && pin.size <= MAX_FIELD)
        require(credential.isNotEmpty() && credential.size <= MAX_FIELD)
    }

    fun trustedHostKey(): ByteArray = pin.copyOf()

    fun privateKey(): ByteArray = credential.copyOf()

    fun acceptsHostKey(presented: ByteArray): Boolean = MessageDigest.isEqual(pin, presented)
}

private const val MAX_FIELD = 1024 * 1024
private const val ALIAS = "jp.ydog.kelpi.hoststorage.v1"

/** Stores each profile as authenticated ciphertext outside Android backup. */
class HostProfileStore(
    context: Context,
) {
    private val directory = File(context.noBackupFilesDir, "host-profiles-v1")

    fun save(
        id: UUID,
        profile: HostProfile,
    ) = synchronized(lock) {
        check(directory.isDirectory || directory.mkdirs())
        val key = keyForWrite()
        val plain = encode(profile)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(id.toString().toByteArray(Charsets.US_ASCII))
            val encrypted = cipher.doFinal(plain)
            val file = AtomicFile(File(directory, id.toString()))
            val stream = file.startWrite()
            try {
                stream.write(cipher.iv)
                stream.write(encrypted)
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        } finally {
            plain.fill(0)
        }
    }

    fun load(id: UUID): HostProfile? =
        synchronized(lock) {
            val file = AtomicFile(File(directory, id.toString()))
            if (!file.baseFile.exists() && !File(directory, "$id.bak").exists()) return@synchronized null
            val key = existingKey() ?: error("Host profile encryption key is unavailable")
            val bytes =
                file.openRead().use { input ->
                    require(input.channel.size() <= 2 * MAX_FIELD + 8192)
                    val data = input.readBytes()
                    require(data.size in 28..(2 * MAX_FIELD + 8192))
                    data
                }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(id.toString().toByteArray(Charsets.US_ASCII))
            val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
            try {
                decode(plain)
            } finally {
                plain.fill(0)
            }
        }

    fun delete(id: UUID) =
        synchronized(lock) {
            AtomicFile(File(directory, id.toString())).delete()
        }

    fun ids(): List<UUID> =
        synchronized(lock) {
            directory
                .listFiles()
                .orEmpty()
                .mapNotNull {
                    runCatching { UUID.fromString(it.name.removeSuffix(".bak")) }.getOrNull()
                }.distinct()
        }

    private fun keyForWrite(): SecretKey {
        existingKey()?.let { return it }
        check(directory.listFiles().isNullOrEmpty()) { "Host profile encryption key is unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec
                    .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private fun existingKey(): SecretKey? =
        KeyStore.getInstance("AndroidKeyStore").run {
            load(null)
            getKey(ALIAS, null) as SecretKey?
        }

    private companion object {
        val lock = Any()
    }
}

private fun encode(profile: HostProfile): ByteArray {
    val output = ByteArrayOutputStream()
    DataOutputStream(output).use {
        it.writeInt(1)
        it.writeUTF(profile.host)
        it.writeInt(profile.port)
        it.writeUTF(profile.username)
        it.writeField(profile.trustedHostKey())
        it.writeField(profile.privateKey())
    }
    return output.toByteArray()
}

private fun DataOutputStream.writeField(value: ByteArray) {
    try {
        writeInt(value.size)
        write(value)
    } finally {
        value.fill(0)
    }
}

private fun decode(bytes: ByteArray): HostProfile =
    DataInputStream(ByteArrayInputStream(bytes)).use {
        require(it.readInt() == 1)
        val host = it.readUTF()
        val port = it.readInt()
        val username = it.readUTF()
        val pin = it.readField()
        val privateKey = it.readField()
        try {
            require(it.available() == 0)
            HostProfile(host, port, username, pin, privateKey)
        } finally {
            pin.fill(0)
            privateKey.fill(0)
        }
    }

private fun DataInputStream.readField(): ByteArray {
    val size = readInt()
    require(size in 1..MAX_FIELD && size <= available())
    return ByteArray(size).also { readFully(it) }
}
