package jp.ydog.kelpi.keys

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/** In-memory RSA credentials. Private material is never included in diagnostic strings. */
class SshKey private constructor(
    private val privatePem: ByteArray,
    val authorizedKey: String,
) {
    /** Returns a copy for a caller to pass to its credential storage or transport. */
    fun privateKeyPem(): ByteArray = privatePem.copyOf()

    override fun toString(): String = "SshKey(redacted)"

    companion object {
        private const val MAX_PEM_BYTES = 16384
        private const val HEADER = "-----BEGIN PRIVATE KEY-----"
        private const val FOOTER = "-----END PRIVATE KEY-----"

        /** Generates an RSA 3072 key in unencrypted PKCS#8 PEM format. */
        fun generate(): SshKey {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(3072)
            val key = generator.generateKeyPair().private as RSAPrivateCrtKey
            return fromKey(key)
        }

        /**
         * Imports one unencrypted PKCS#8 PEM RSA private key, 2048–8192 bits and up to 16 KiB.
         * Encrypted keys, OpenSSH and PKCS#1 private key formats are not supported.
         * The caller owns and closes [input].
         *
         * @throws IllegalArgumentException if the input is too large, malformed, or not a valid RSA key.
         */
        fun import(input: InputStream): SshKey {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(bytes.size() + count <= MAX_PEM_BYTES) { "Private key is too large" }
                bytes.write(buffer, 0, count)
            }
            val text = bytes.toString("US-ASCII").trim()
            require(text.startsWith(HEADER) && text.endsWith(FOOTER)) { "Expected unencrypted PKCS#8 PEM" }
            val body = text.substring(HEADER.length, text.length - FOOTER.length).filterNot { it in " \t\r\n" }
            val der = Base64.getDecoder().decode(body)
            val key =
                try {
                    KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der)) as? RSAPrivateCrtKey
                } catch (_: Exception) {
                    null
                }
            requireNotNull(key) { "Invalid RSA private key" }
            validate(key)
            return fromKey(key)
        }

        private fun validate(key: RSAPrivateCrtKey) {
            val p = key.primeP
            val q = key.primeQ
            val e = key.publicExponent
            val d = key.privateExponent
            require(key.modulus.bitLength() in 2048..8192 && p > BigInteger.ONE && q > BigInteger.ONE && d.signum() > 0) {
                "Invalid RSA private key"
            }
            val p1 = p.subtract(BigInteger.ONE)
            val q1 = q.subtract(BigInteger.ONE)
            require(
                p != q && p < key.modulus && q < key.modulus && p.multiply(q) == key.modulus &&
                    p.isProbablePrime(80) && q.isProbablePrime(80) && e > BigInteger.ONE && e.testBit(0) &&
                    e.multiply(d).mod(p1) == BigInteger.ONE && e.multiply(d).mod(q1) == BigInteger.ONE &&
                    d.mod(p1) == key.primeExponentP && d.mod(q1) == key.primeExponentQ &&
                    q.multiply(key.crtCoefficient).mod(p) == BigInteger.ONE,
            ) { "Invalid RSA private key" }
        }

        private fun fromKey(key: RSAPrivateCrtKey): SshKey {
            val encoded = Base64.getEncoder().encodeToString(key.encoded)
            val pem = "$HEADER\n${encoded.chunked(64).joinToString("\n")}\n$FOOTER\n"
            val publicBytes = ByteArrayOutputStream()
            DataOutputStream(publicBytes).use { out ->
                fun writeField(bytes: ByteArray) {
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
                writeField("ssh-rsa".toByteArray(Charsets.US_ASCII))
                writeField(key.publicExponent.toByteArray())
                writeField(key.modulus.toByteArray())
            }
            return SshKey(pem.toByteArray(Charsets.US_ASCII), "ssh-rsa ${Base64.getEncoder().encodeToString(publicBytes.toByteArray())}")
        }
    }
}
