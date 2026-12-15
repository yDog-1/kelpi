package jp.ydog.kelpi.hoststorage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostProfileTest {
    @Test
    fun `only the explicitly trusted host key is accepted`() {
        val pin = byteArrayOf(1, 2, 3)
        val secret = byteArrayOf(4, 5, 6)
        val profile = HostProfile("example.org", 22, "user", pin, secret)
        pin.fill(0)
        secret.fill(0)

        assertTrue(profile.acceptsHostKey(byteArrayOf(1, 2, 3)))
        assertFalse(profile.acceptsHostKey(byteArrayOf(1, 2, 4)))
        assertArrayEquals(byteArrayOf(4, 5, 6), profile.privateKey())
        profile.privateKey().fill(0)
        assertArrayEquals(byteArrayOf(4, 5, 6), profile.privateKey())
        assertFalse(profile.toString().contains("4, 5, 6"))
    }
}
