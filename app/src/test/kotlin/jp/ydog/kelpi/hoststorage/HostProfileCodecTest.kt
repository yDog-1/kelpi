package jp.ydog.kelpi.hoststorage

import jp.ydog.kelpi.host.StructuredTerminalAddress
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun `version one and version two retain credentials`() {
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
        assertNull(legacy.structuredTerminal)
        assertArrayEquals(pin, legacy.trustedHostKey())
        assertArrayEquals(secret, legacy.privateKey())
        val updated =
            HostProfile(
                legacy.host,
                legacy.port,
                legacy.username,
                legacy.trustedHostKey(),
                legacy.privateKey(),
                StructuredTerminalAddress("box/t1b"),
            )
        val restored = decode(encode(updated))
        assertEquals(StructuredTerminalAddress("box/t1b"), restored.structuredTerminal)
        assertArrayEquals(pin, restored.trustedHostKey())
        assertArrayEquals(secret, restored.privateKey())
        assertNull(decode(encode(legacy)).structuredTerminal)
    }

    @Test
    fun `strict version rejects malformed and truncated records`() {
        val record = encode(HostProfile("example.org", 22, "user", pin, secret, StructuredTerminalAddress("t1")))
        for (length in 0 until record.size) {
            assertThrows(Exception::class.java) { decode(record.copyOf(length)) }
        }
        assertThrows(Exception::class.java) { decode(record + 0) }
        val badVersion = record.copyOf().also { it[3] = 3 }
        assertThrows(Exception::class.java) { decode(badVersion) }
        val badTerminal = record.copyOf().also { it[it.lastIndex] = 'a'.code.toByte() }
        assertThrows(Exception::class.java) { decode(badTerminal) }
    }

    @Test
    fun `authenticated record rejects tampering and a different profile id`() {
        val id = UUID.randomUUID()
        val key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(id.toString().toByteArray(Charsets.US_ASCII))
        val profile = HostProfile("example.org", 22, "user", pin, secret, StructuredTerminalAddress("t1"))
        val record = cipher.iv + cipher.doFinal(encode(profile))
        val file = Files.createTempFile("profile", ".bin")
        try {
            Files.write(file, record)
            assertEquals(StructuredTerminalAddress("t1"), readProfile(file, id, key).structuredTerminal)
            assertThrows(AEADBadTagException::class.java) { readProfile(file, UUID.randomUUID(), key) }
            record[record.lastIndex] = (record.last().toInt() xor 1).toByte()
            Files.write(file, record)
            assertThrows(AEADBadTagException::class.java) { readProfile(file, id, key) }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun `only stable core terminal ids are accepted`() {
        for (id in listOf("t1", "t9z", "t100", "box/t1b", "t6kf3jk5")) StructuredTerminalAddress(id)
        for (id in listOf("", "t0", "name", "t1a", "t1l", "t1B", "t6kf3jk6", "t9zzzzzzzzzz", "/t1", "box/", "a/b/t1")) {
            assertThrows(id, IllegalArgumentException::class.java) { StructuredTerminalAddress(id) }
        }
    }

    @Test
    fun `address round trips with a core machine name or route id`() {
        val machines = listOf("can-desktop", "w_2.b", "1.2.3.4", "t3po", "t0", "z".repeat(32), "0123456789abcdef".repeat(2))
        for (machine in machines) {
            val address = StructuredTerminalAddress("$machine/t1")
            val profile = HostProfile("example.org", 22, "user", pin, secret, address)
            assertEquals(address, decode(encode(profile)).structuredTerminal)
        }
    }

    @Test
    fun `machine qualifier cannot be shaped like a terminal id`() {
        for (machine in listOf("t7", "t1b", "t9zzzzzzzzzz")) {
            assertThrows("$machine/t1", IllegalArgumentException::class.java) { StructuredTerminalAddress("$machine/t1") }
        }
    }

    @Test
    fun `machine qualifier must fit the core name grammar`() {
        for (machine in listOf("a".repeat(33), "a".repeat(64), "Rohan", "a b", "-x", ".x", "café", "\$x")) {
            assertThrows("$machine/t1", IllegalArgumentException::class.java) { StructuredTerminalAddress("$machine/t1") }
        }
    }
}
