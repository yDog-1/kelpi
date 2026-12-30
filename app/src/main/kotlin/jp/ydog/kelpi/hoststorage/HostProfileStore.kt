package jp.ydog.kelpi.hoststorage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A profile is created only after the caller has explicitly trusted the host key. */
class HostProfile internal constructor(
    val host: String,
    val port: Int,
    val username: String,
    trustedHostKey: ByteArray,
    privateKey: ByteArray,
    internal val piManagement: PiManagementSetting?,
) {
    constructor(host: String, port: Int, username: String, trustedHostKey: ByteArray, privateKey: ByteArray) :
        this(host, port, username, trustedHostKey, privateKey, null)

    private val pin = trustedHostKey.copyOf()
    private val credential = privateKey.copyOf()

    init {
        require(host.isNotBlank() && host.length <= 1024)
        require(port in 1..65535)
        require(username.isNotBlank() && username.length <= 1024)
        require(pin.isNotEmpty() && pin.size <= MAX_FIELD)
        require(credential.isNotEmpty() && credential.size <= MAX_FIELD)
    }

    internal fun pinFingerprint(): String =
        "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(pin))

    internal fun withPiManagement(setting: PiManagementSetting): HostProfile = HostProfile(host, port, username, pin, credential, setting)

    // Permission to manage Pi on the previous server identity does not transfer to a replacement key.
    internal fun withReplacementKey(key: ByteArray): HostProfile = HostProfile(host, port, username, key, credential)

    fun trustedHostKey(): ByteArray = pin.copyOf()

    fun privateKey(): ByteArray = credential.copyOf()

    fun acceptsHostKey(presented: ByteArray): Boolean = MessageDigest.isEqual(pin, presented)
}

/** Stored in the authenticated host profile; disabling retains the path for explicit cleanup. */
internal data class PiManagementSetting(
    val directory: String,
    val enabled: Boolean,
) {
    init {
        require(validPiDirectory(directory))
    }
}

internal fun validPiDirectory(path: String): Boolean =
    path.length in 2..1024 && path.startsWith('/') &&
        path.drop(1).split('/').all { part ->
            part.isNotEmpty() && part != "." && part != ".." && part.none(Char::isISOControl)
        }

private const val MAX_FIELD = 1024 * 1024
private const val MAX_RECORD = 2 * MAX_FIELD + 12_288
private const val ALIAS = "jp.ydog.kelpi.hoststorage.v1"

/**
 * Stores authenticated ciphertext outside Android backup. Access is serialized within one process only.
 * If a save stops before the caller sees its result, reload the record before retrying the save.
 */
class HostProfileStore internal constructor(
    private val directory: Path,
    private val existingKey: () -> SecretKey?,
    private val createKey: () -> SecretKey,
) {
    constructor(context: Context) : this(
        context.noBackupFilesDir.toPath().resolve("host-profiles-v1"),
        ::androidKey,
        ::createAndroidKey,
    )

    fun save(
        id: UUID,
        profile: HostProfile,
    ) = synchronized(lock) {
        Files.createDirectories(directory)
        val files = ProfileFiles(directory, id)
        check(!files.hasRemovalMarker()) { "Host profile removal is pending" }
        val record = files.committedRecord()
        val key =
            existingKey() ?: run {
                check(record == null && committedIds().isEmpty()) { "Host profile encryption key is unavailable" }
                createKey()
            }
        if (record != null) readProfile(record, id, key)

        val plain = encode(profile)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(id.toString().toByteArray(Charsets.US_ASCII))
            files.write(record, cipher.iv, cipher.doFinal(plain))
        } finally {
            plain.fill(0)
        }
    }

    fun load(id: UUID): HostProfile? =
        synchronized(lock) {
            val files = ProfileFiles(directory, id)
            if (files.hasRemovalMarker()) return@synchronized null
            val record = files.committedRecord() ?: return@synchronized null
            val key = existingKey() ?: error("Host profile encryption key is unavailable")
            readProfile(record, id, key)
        }

    /** Storage-only deletion for standalone probes. App removal must retire consumers and drafts first. */
    fun delete(id: UUID) =
        synchronized(lock) {
            val files = ProfileFiles(directory, id)
            check(!files.hasRemovalMarker()) { "Host profile removal is pending" }
            files.delete()
        }

    fun ids(): List<UUID> =
        synchronized(lock) {
            committedIds().filterNot { ProfileFiles(directory, it).hasRemovalMarker() }
        }

    internal fun pendingRemovalIds(): List<UUID> =
        synchronized(lock) {
            entryNames().filter { it.endsWith(REMOVING) }.mapNotNull { recordId(it.removeSuffix(REMOVING)) }
        }

    internal fun beginRemoval(id: UUID): Boolean = synchronized(lock) { ProfileFiles(directory, id).beginRemoval() }

    internal fun hasRemovalIntent(id: UUID): Boolean = synchronized(lock) { ProfileFiles(directory, id).hasRemovalIntent() }

    internal fun finishRemoval(id: UUID) = synchronized(lock) { ProfileFiles(directory, id).finishRemoval() }

    private fun committedIds(): List<UUID> = entryNames().mapNotNull { recordId(it.removeSuffix(".bak")) }.distinct()

    private fun entryNames(): List<String> {
        val entries =
            try {
                Files.newDirectoryStream(directory)
            } catch (_: NoSuchFileException) {
                return emptyList()
            }
        return entries.use { files -> files.map { it.fileName.toString() } }
    }

    private companion object {
        val lock = Any()
    }
}

private fun createAndroidKey(): SecretKey =
    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(
            KeyGenParameterSpec
                .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        generateKey()
    }

private fun androidKey(): SecretKey? =
    KeyStore.getInstance("AndroidKeyStore").run {
        load(null)
        getKey(ALIAS, null) as SecretKey?
    }

private const val REMOVING = ".removing"

private class ProfileFiles(
    directory: Path,
    id: UUID,
) {
    private val base = directory.resolve(id.toString())
    private val backup = directory.resolve("$id.bak")
    private val pending = directory.resolve("$id.new")
    private val removing = directory.resolve("$id$REMOVING")

    fun hasRemovalMarker(): Boolean = removing.attributes() != null

    fun hasRemovalIntent(): Boolean {
        val attributes = removing.attributes() ?: return false
        if (!attributes.isRegularFile || attributes.size() != 0L) throw IOException("Invalid host profile removal marker")
        return true
    }

    fun beginRemoval(): Boolean {
        if (hasRemovalIntent()) return true
        if (base.attributes() == null && backup.attributes() == null) return false
        // Creating an empty marker is atomic; there is no marker payload to write or recover.
        Files.createFile(removing)
        return true
    }

    fun finishRemoval() {
        if (!hasRemovalIntent()) return
        // Validate all paths before unlinking any. Corrupt ciphertext can still be removed without a key.
        listOf(pending, base, backup).forEach { it.isRecord() }
        delete()
        Files.delete(removing)
    }

    // Legacy AtomicFile considers the backup authoritative until the backup is removed.
    fun committedRecord(): Path? =
        when {
            backup.isRecord() -> backup
            base.isRecord() -> base
            else -> null
        }

    fun write(
        record: Path?,
        iv: ByteArray,
        ciphertext: ByteArray,
    ) {
        FileChannel.open(pending, CREATE, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS).use { channel ->
            val output = Channels.newOutputStream(channel)
            output.write(iv)
            output.write(ciphertext)
            channel.force(true)
        }
        if (record == backup) Files.move(backup, base, ATOMIC_MOVE, REPLACE_EXISTING)
        Files.move(pending, base, ATOMIC_MOVE, REPLACE_EXISTING)
    }

    fun delete() {
        Files.deleteIfExists(pending)
        Files.deleteIfExists(base)
        Files.deleteIfExists(backup)
    }
}

private fun Path.isRecord(): Boolean {
    val attributes = attributes() ?: return false
    if (!attributes.isRegularFile) throw IOException("Host profile record is not a regular file: $fileName")
    return true
}

private fun Path.attributes(): BasicFileAttributes? =
    try {
        Files.readAttributes(this, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: NoSuchFileException) {
        null
    }

private fun recordId(name: String): UUID? =
    try {
        UUID.fromString(name).takeIf { it.toString() == name }
    } catch (_: IllegalArgumentException) {
        null
    }

internal fun readProfile(
    record: Path,
    id: UUID,
    key: SecretKey,
): HostProfile {
    val bytes =
        Files.newByteChannel(record, NOFOLLOW_LINKS).use { channel ->
            require(channel.size() in 28L..MAX_RECORD.toLong())
            val data = Channels.newInputStream(channel).readBytes()
            require(data.size in 28..MAX_RECORD)
            data
        }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
    cipher.updateAAD(id.toString().toByteArray(Charsets.US_ASCII))
    val plain = cipher.doFinal(bytes, 12, bytes.size - 12)
    try {
        return decode(plain)
    } finally {
        plain.fill(0)
    }
}

internal fun encode(profile: HostProfile): ByteArray {
    val output = ByteArrayOutputStream()
    DataOutputStream(output).use {
        val setting = profile.piManagement
        it.writeInt(if (setting == null) 1 else 3)
        it.writeUTF(profile.host)
        it.writeInt(profile.port)
        it.writeUTF(profile.username)
        it.writeField(profile.trustedHostKey())
        it.writeField(profile.privateKey())
        if (setting != null) {
            it.writeUTF(setting.directory)
            it.writeByte(if (setting.enabled) 1 else 0)
        }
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

internal fun decode(bytes: ByteArray): HostProfile =
    DataInputStream(ByteArrayInputStream(bytes)).use {
        val version = it.readInt()
        require(version in 1..3)
        val host = it.readUTF()
        val port = it.readInt()
        val username = it.readUTF()
        val pin = it.readField()
        val privateKey = it.readField()
        try {
            if (version == 2) {
                when (it.readUnsignedByte()) {
                    0 -> Unit
                    1 -> it.readUTF()
                    else -> throw IllegalArgumentException("Invalid terminal address marker")
                }
            }
            val setting =
                if (version == 3) {
                    val directory = it.readUTF()
                    val enabled = it.readUnsignedByte()
                    require(enabled in 0..1)
                    PiManagementSetting(directory, enabled == 1)
                } else {
                    null
                }
            require(it.available() == 0)
            HostProfile(host, port, username, pin, privateKey, setting)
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
