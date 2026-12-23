package jp.ydog.kelpi.setup

import jp.ydog.kelpi.host.StructuredTerminalAddress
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
    companion object {
        private val credential by lazy { SshKey.generate() }
        private val pin by lazy { credential.authorizedKey }
    }

    private fun ready(hasTerminalRenderer: Boolean = true) =
        SetupDraft(hasTerminalRenderer).apply {
            host = " example.org "
            port = "2222"
            username = " alice "
            hostKey = pin
            this.credential = SetupDraftTest.credential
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
        assertTrue(preview.blob().contentEquals(input.hostKeyBlob()))
        assertTrue(preview.fingerprint.startsWith("SHA256:"))
        assertSame(credential, input.credential)
        assertNull(input.structuredTerminal)
    }

    @Test
    fun submittedPinCannotBeChangedThroughReturnedBytes() {
        val expected = Base64.getDecoder().decode(pin.split(' ')[1])
        val input = ready().consume()!!
        input.hostKeyBlob().fill(0)
        assertTrue(expected.contentEquals(input.hostKeyBlob()))
    }

    @Test
    fun editingOnlyThePinCommentKeepsConfirmation() {
        val draft = ready()
        val key = pin.split(' ').take(2).joinToString(" ")
        draft.hostKey = "$key new comment"

        val input = draft.consume()!!
        assertTrue(Base64.getDecoder().decode(key.substringAfter(' ')).contentEquals(input.hostKeyBlob()))
    }

    @Test
    fun terminalSelectionIsRevalidatedWithoutResettingHostTrust() {
        val draft = ready()
        draft.structuredTerminal = " box/t1 "
        assertEquals(StructuredTerminalAddress("box/t1"), (draft.validate() as SetupValidation.Valid).value.structuredTerminal)
        draft.structuredTerminal = "bad/address"
        assertTrue(draft.confirmed)
        assertTrue(SetupField.StructuredTerminal in (draft.validate() as SetupValidation.Invalid).errors)
        assertNull(draft.consume())
        draft.structuredTerminal = "t2"
        assertTrue(draft.confirmed)
        assertEquals(StructuredTerminalAddress("t2"), draft.consume()!!.structuredTerminal)
    }

    @Test
    fun rendererOnAllowsBlankAddressForTerminalOnlyAccess() {
        for (address in listOf("", "  ")) {
            val draft = ready(hasTerminalRenderer = true).apply { structuredTerminal = address }
            assertNull(draft.consume()!!.structuredTerminal)
        }
    }

    @Test
    fun rendererOffRequiresAValidStructuredAddressBeforeSubmitting() {
        val draft = ready(hasTerminalRenderer = false)
        for (address in listOf("", "  ", "bad/address")) {
            draft.structuredTerminal = address
            assertEquals(SetupValidation.Invalid(setOf(SetupField.StructuredTerminal)), draft.validate())
            assertNull(draft.consume())
        }
        draft.structuredTerminal = " box/t1 "
        assertEquals(StructuredTerminalAddress("box/t1"), draft.consume()?.structuredTerminal)
    }

    @Test
    fun rejectsMalformedAndMismatchedPins() {
        val draft = ready()
        val invalidPins =
            listOf(
                "SHA256:abc",
                "ssh-rsa !!!",
                "ssh-ed25519 ${pin.substringAfter(' ')}",
                "ssh-rsa AAAA",
                "ssh-rsa AAAAB3NzaC1yc2EB",
                "ssh-rsa\n${pin.substringAfter(' ')}",
                "$pin\n$pin",
                "$pin comment\u2028$pin",
                "$pin comment\u0000",
                keyLine("ssh-rsa", byteArrayOf(3), byteArrayOf(15)),
                keyLine("ssh-rsa", byteArrayOf(1), ByteArray(256) { 127 }),
                keyLine("ssh-rsa", byteArrayOf(4), ByteArray(256) { 127 }),
                keyLine("ssh-rsa", byteArrayOf(3), ByteArray(256) { 126 }),
                keyLine("ssh-rsa", byteArrayOf(0, 3), ByteArray(256) { 127 }),
                keyLine("ecdsa-sha2-nistp256", "nistp256".toByteArray(), byteArrayOf(4) + ByteArray(64)),
                keyLine("ssh-ed25519", ByteArray(32)),
            )
        for (invalid in invalidPins) {
            draft.hostKey = invalid
            assertNull(invalid, draft.hostKeyPreview())
            assertTrue(SetupField.HostKey in (draft.validate() as SetupValidation.Invalid).errors)
        }
        draft.hostKey = "$pin ordinary\tcomment\r\n"
        assertNotNull(draft.hostKeyPreview())
        draft.hostKey = "x".repeat(16385)
        assertNull(draft.hostKeyPreview())
    }

    private fun keyLine(
        algorithm: String,
        vararg fields: ByteArray,
    ): String {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            for (field in arrayOf(algorithm.toByteArray(), *fields)) {
                output.writeInt(field.size)
                output.write(field)
            }
        }
        return "$algorithm ${Base64.getEncoder().encodeToString(bytes.toByteArray())}"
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
    fun acceptsOnlyBareHostnamesAndIpLiterals() {
        val draft = ready()
        for (host in listOf("box", "example.org.", "192.0.2.42", "2001:db8::1", "::ffff:192.0.2.42")) {
            draft.host = host
            draft.confirmed = true
            assertTrue(host, draft.validate() is SetupValidation.Valid)
        }
        for (host in listOf(
            "ssh://box",
            "https://box/path",
            "box:22",
            "alice@box",
            "box/path",
            "box?query",
            "box#fragment",
            "[2001:db8::1]",
            "fe80::1%wlan0",
            "2001:::1",
            "192.0.2.256",
            "127.1",
            "bad..box",
            "a".repeat(64),
        )) {
            draft.host = host
            draft.confirmed = true
            assertTrue(host, SetupField.Host in (draft.validate() as SetupValidation.Invalid).errors)
        }
    }

    @Test
    fun rejectsUsernamesTheSdkCannotUse() {
        val draft = ready()
        for (username in listOf("alice@host", "alice:host", "alice bob", "a".repeat(1025))) {
            draft.username = username
            assertTrue(username, SetupField.Username in (draft.validate() as SetupValidation.Invalid).errors)
        }
    }

    @Test
    fun confirmationCannotValidateAnInvalidPin() {
        val draft = ready()
        draft.hostKey = "bad"
        draft.confirmed = true
        assertFalse(draft.confirmed)
        assertTrue(SetupField.HostKey in (draft.validate() as SetupValidation.Invalid).errors)
        draft.hostKey = pin
        assertFalse(draft.confirmed)
    }

    @Test
    fun continueConsumesOnlyTheCurrentConfirmedInput() {
        val draft = ready()
        assertTrue(draft.validate() is SetupValidation.Valid)

        draft.host = "ssh://other.example"
        assertNull(draft.consume())
        draft.host = "example.org"
        assertNull(draft.consume())
        draft.confirmed = true
        draft.hostKey = "$pin another comment"
        draft.username = "bob"

        val input = draft.consume()!!
        assertEquals("bob", input.username)
        assertSame(credential, input.credential)
        assertNull(draft.consume())
    }

    @Test
    fun changingToAnotherValidPinRequiresVerification() {
        val draft = ready()
        val replacement = SshKey.generate().authorizedKey
        draft.hostKey = replacement
        assertNotNull(draft.hostKeyPreview())
        assertNull(draft.consume())
        draft.hostKey = pin
        assertNull(draft.consume())
    }

    @Test
    fun incompleteFieldsCannotBecomeAnInput() {
        val draft = SetupDraft(hasTerminalRenderer = true)
        draft.port = "65536"
        val errors = (draft.validate() as SetupValidation.Invalid).errors
        assertEquals(SetupField.entries.toSet() - SetupField.StructuredTerminal, errors)
        draft.port = "0"
        assertTrue(SetupField.Port in (draft.validate() as SetupValidation.Invalid).errors)
    }
}
