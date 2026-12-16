package jp.ydog.kelpi.setup

import jp.ydog.kelpi.keys.SshKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Base64

class SetupDraftTest {
    private val credential = SshKey.generate()
    private val pin = credential.authorizedKey

    private fun ready() =
        SetupDraft().apply {
            host = " example.org "
            port = "2222"
            username = " alice "
            hostKey = pin
            this.credential = this@SetupDraftTest.credential
            confirmed = true
        }

    @Test
    fun validInputIncludesParsedPinAndCredential() {
        val draft = ready()
        val preview = draft.hostKeyPreview()!!
        val input = (draft.validate() as SetupValidation.Valid).value
        assertEquals("example.org", input.host)
        assertEquals(2222, input.port)
        assertEquals("alice", input.username)
        assertEquals(preview, input.hostKey)
        assertTrue(preview.fingerprint.startsWith("SHA256:"))
        assertSame(credential, input.credential)
    }

    @Test
    fun rejectsMalformedAndMismatchedPins() {
        val draft = ready()
        for (invalid in listOf(
            "SHA256:abc",
            "ssh-rsa !!!",
            "ssh-ed25519 ${pin.substringAfter(' ')}",
            "ssh-rsa AAAA",
            "ssh-rsa AAAAB3NzaC1yc2EB",
        )) {
            draft.hostKey = invalid
            assertNull(draft.hostKeyPreview())
            assertTrue(SetupField.HostKey in (draft.validate() as SetupValidation.Invalid).errors)
        }
        draft.hostKey = "$pin ordinary comment"
        assertNotNull(draft.hostKeyPreview())
        draft.hostKey = "x".repeat(16385)
        assertNull(draft.hostKeyPreview())
    }

    @Test
    fun validatesEd25519KeyStructure() {
        fun encoded(size: Int): String {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                val algorithm = "ssh-ed25519".toByteArray()
                output.writeInt(algorithm.size)
                output.write(algorithm)
                output.writeInt(size)
                output.write(ByteArray(size) { 1 })
            }
            return "ssh-ed25519 ${Base64.getEncoder().encodeToString(bytes.toByteArray())}"
        }
        val draft = ready()
        draft.hostKey = encoded(32)
        assertNotNull(draft.hostKeyPreview())
        draft.hostKey = encoded(31)
        assertNull(draft.hostKeyPreview())
    }

    @Test
    fun changesToEndpointOrPinRequireConfirmationAgain() {
        val draft = ready()
        draft.host = "other.example"
        assertFalse(draft.confirmed)
        draft.confirmed = true
        draft.port = "22"
        assertFalse(draft.confirmed)
        draft.confirmed = true
        draft.hostKey = "bad"
        assertFalse(draft.confirmed)
        draft.hostKey = pin
        draft.confirmed = true
        draft.host = draft.host
        assertTrue(draft.confirmed)
    }

    @Test
    fun rejectsOversizedHostAndUsername() {
        val draft = ready()
        draft.host = "a".repeat(1024)
        draft.username = "b".repeat(1024)
        draft.confirmed = true
        assertTrue(draft.validate() is SetupValidation.Valid)
        draft.host += "a"
        draft.username += "b"
        val errors = (draft.validate() as SetupValidation.Invalid).errors
        assertTrue(SetupField.Host in errors)
        assertTrue(SetupField.Username in errors)
    }

    @Test
    fun confirmationCannotValidateAnInvalidPin() {
        val draft = ready()
        draft.hostKey = "bad"
        draft.confirmed = true
        assertTrue(SetupField.HostKey in (draft.validate() as SetupValidation.Invalid).errors)
        draft.hostKey = pin
        assertFalse(draft.confirmed)
    }

    @Test
    fun incompleteFieldsCannotBecomeAnInput() {
        val draft = SetupDraft()
        draft.port = "65536"
        val errors = (draft.validate() as SetupValidation.Invalid).errors
        assertEquals(SetupField.entries.toSet(), errors)
        draft.port = "0"
        assertTrue(SetupField.Port in (draft.validate() as SetupValidation.Invalid).errors)
    }
}
