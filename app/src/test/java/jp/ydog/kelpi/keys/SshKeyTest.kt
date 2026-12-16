package jp.ydog.kelpi.keys

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPrivateKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

class SshKeyTest {
    @Test
    fun generatedAndImportedKeysSignForTheirAuthorizedPublicKey() {
        val generated = SshKey.generate()
        val imported = SshKey.import(ByteArrayInputStream(generated.privateKeyPem()))
        assertEquals(generated.authorizedKey, imported.authorizedKey)
        for (key in listOf(generated, imported)) {
            val fields = key.authorizedKey.split(" ")
            assertEquals("ssh-rsa", fields[0])
            val input = DataInputStream(ByteArrayInputStream(Base64.getDecoder().decode(fields[1])))

            fun field(): ByteArray = ByteArray(input.readInt()).also { input.readFully(it) }
            assertEquals("ssh-rsa", String(field(), Charsets.US_ASCII))
            val exponent = BigInteger(field())
            val modulus = BigInteger(field())
            assertEquals(3072, modulus.bitLength())
            assertEquals(0, input.available())
            val factory = KeyFactory.getInstance("RSA")
            val publicKey = factory.generatePublic(RSAPublicKeySpec(modulus, exponent)) as RSAPublicKey
            val pem = String(key.privateKeyPem(), Charsets.US_ASCII)
            val body = pem.lines().filterNot { it.startsWith("-----") }.joinToString("")
            val privateKey = factory.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)))
            val signature = Signature.getInstance("SHA256withRSA")
            signature.initSign(privateKey)
            signature.update("test".toByteArray())
            val signed = signature.sign()
            signature.initVerify(publicKey)
            signature.update("test".toByteArray())
            assertTrue(signature.verify(signed))
        }
        val copy = generated.privateKeyPem()
        copy.fill(0)
        assertArrayEquals(imported.privateKeyPem(), generated.privateKeyPem())
        assertFalse(generated.toString().contains("PRIVATE KEY"))
    }

    @Test
    fun importsAnIndependentlyGeneratedPkcs8RsaKey() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val public = pair.public as RSAPublicKey
        val imported = importPkcs8(pair.private.encoded)
        val blob = Base64.getDecoder().decode(imported.authorizedKey.substringAfter(' '))
        val fields = DataInputStream(blob.inputStream())

        fun field(): ByteArray = ByteArray(fields.readInt()).also { fields.readFully(it) }
        assertEquals("ssh-rsa", String(field(), Charsets.US_ASCII))
        assertEquals(public.publicExponent, BigInteger(field()))
        assertEquals(public.modulus, BigInteger(field()))
    }

    @Test
    fun rejectsNonRsaAndNonCrtPkcs8KeysWithoutProviderDetails() {
        val ec =
            KeyPairGenerator
                .getInstance("EC")
                .apply { initialize(256) }
                .generateKeyPair()
                .private
        val rsa =
            KeyPairGenerator
                .getInstance("RSA")
                .apply { initialize(2048) }
                .generateKeyPair()
                .private as RSAPrivateKey
        val nonCrt = KeyFactory.getInstance("RSA").generatePrivate(RSAPrivateKeySpec(rsa.modulus, rsa.privateExponent))
        for (key in listOf(ec, nonCrt)) {
            val failure = assertThrows(IllegalArgumentException::class.java) { importPkcs8(key.encoded) }
            assertEquals("Invalid RSA private key", failure.message)
            assertEquals(null, failure.cause)
        }
    }

    private fun importPkcs8(der: ByteArray): SshKey {
        val encoded = Base64.getEncoder().encode(der)
        der.fill(0)
        val pem = "-----BEGIN PRIVATE KEY-----\n".toByteArray() + encoded + "\n-----END PRIVATE KEY-----\n".toByteArray()
        encoded.fill(0)
        return try {
            SshKey.import(pem.inputStream())
        } finally {
            pem.fill(0)
        }
    }

    @Test
    fun rejectsUnsupportedMalformedAndOversizedInputs() {
        for (text in listOf(
            "",
            "-----BEGIN RSA PRIVATE KEY-----\nAA==\n-----END RSA PRIVATE KEY-----",
            "-----BEGIN PRIVATE KEY-----\n!!!!\n-----END PRIVATE KEY-----",
            "x".repeat(16385),
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                SshKey.import(ByteArrayInputStream(text.toByteArray()))
            }
        }
    }
}
