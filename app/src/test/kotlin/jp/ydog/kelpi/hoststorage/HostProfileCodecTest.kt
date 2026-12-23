package jp.ydog.kelpi.hoststorage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

class HostProfileCodecTest {
    private val pin = byteArrayOf(1, 2, 3)
    private val secret = byteArrayOf(4, 5, 6)

    @Test
    fun `version one retains credentials after round trip`() {
        val old =
            ByteArrayOutputStream()
                .also { bytes ->
                    DataOutputStream(bytes).use {
                        it.writeInt(1)
                        it.writeUTF("example.org")
                        it.writeInt(22)
                        it.writeUTF("user")
                        it.writeInt(pin.size)
                        it.write(pin)
                        it.writeInt(secret.size)
                        it.write(secret)
                    }
                }.toByteArray()
        val legacy = decode(old)
        assertArrayEquals(pin, legacy.trustedHostKey())
        assertArrayEquals(secret, legacy.privateKey())
        val restored = decode(encode(legacy))
        assertEquals("example.org", restored.host)
        assertEquals(22, restored.port)
        assertEquals("user", restored.username)
        assertArrayEquals(pin, restored.trustedHostKey())
        assertArrayEquals(secret, restored.privateKey())
    }

    @Test
    fun `legacy invalid terminal address does not prevent credential recovery`() {
        val record =
            ByteArrayOutputStream()
                .also { bytes ->
                    DataOutputStream(bytes).use {
                        it.writeInt(2)
                        it.writeUTF("example.org")
                        it.writeInt(22)
                        it.writeUTF("user")
                        it.writeInt(pin.size)
                        it.write(pin)
                        it.writeInt(secret.size)
                        it.write(secret)
                        it.writeByte(1)
                        it.writeUTF("not a terminal address")
                    }
                }.toByteArray()
        val profile = decode(record)
        assertEquals("example.org", profile.host)
        assertEquals(22, profile.port)
        assertEquals("user", profile.username)
        assertArrayEquals(pin, profile.trustedHostKey())
        assertArrayEquals(secret, profile.privateKey())

        val id = UUID.randomUUID()
        val key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(id.toString().toByteArray(Charsets.US_ASCII))
        val directory = Files.createTempDirectory("legacy-profile")
        val file = directory.resolve(id.toString())
        try {
            Files.write(file, cipher.iv + cipher.doFinal(record))
            val store = HostProfileStore(directory, { key }, { key })
            store.save(id, checkNotNull(store.load(id)))
            val restored = checkNotNull(store.load(id))
            assertEquals("example.org", restored.host)
            assertEquals(22, restored.port)
            assertEquals("user", restored.username)
            assertArrayEquals(pin, restored.trustedHostKey())
            assertArrayEquals(secret, restored.privateKey())
            assertArrayEquals(encode(profile), encode(restored))
            assertEquals(1, java.io.DataInputStream(encode(restored).inputStream()).readInt())
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(directory)
        }
    }

    @Test
    fun `strict version rejects malformed and truncated records`() {
        val record = encode(HostProfile("example.org", 22, "user", pin, secret))
        for (length in 0 until record.size) {
            assertThrows(Exception::class.java) { decode(record.copyOf(length)) }
        }
        assertThrows(Exception::class.java) { decode(record + 0) }
        val badVersion = record.copyOf().also { it[3] = 3 }
        assertThrows(Exception::class.java) { decode(badVersion) }
    }

    @Test
    fun `authenticated record rejects tampering and a different profile id`() {
        val id = UUID.randomUUID()
        val key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(id.toString().toByteArray(Charsets.US_ASCII))
        val profile = HostProfile("example.org", 22, "user", pin, secret)
        val record = cipher.iv + cipher.doFinal(encode(profile))
        val file = Files.createTempFile("profile", ".bin")
        try {
            Files.write(file, record)
            val restored = readProfile(file, id, key)
            assertArrayEquals(pin, restored.trustedHostKey())
            assertArrayEquals(secret, restored.privateKey())
            assertThrows(AEADBadTagException::class.java) { readProfile(file, UUID.randomUUID(), key) }
            record[record.lastIndex] = (record.last().toInt() xor 1).toByte()
            Files.write(file, record)
            assertThrows(AEADBadTagException::class.java) { readProfile(file, id, key) }
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
