package jp.ydog.kelpi.keys

import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateCrtKey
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
        private val pkcs8Provider by lazy { BouncyCastleProvider() }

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
            val pem = ByteArray(MAX_PEM_BYTES + 1)
            try {
                var size = 0
                while (size < pem.size) {
                    val count = input.read(pem, size, pem.size - size)
                    if (count < 0) break
                    size += count
                }
                return fromKey(parsePrivatePem(pem, size))
            } finally {
                pem.fill(0)
            }
        }

        internal fun parsePrivatePem(
            pem: ByteArray,
            size: Int = pem.size,
        ): RSAPrivateCrtKey {
            require(size <= MAX_PEM_BYTES) { "Private key is too large" }
            var first = 0
            var last = size
            while (first < last && pem[first].isPemWhitespace()) first++
            while (last > first && pem[last - 1].isPemWhitespace()) last--
            val bodyStart = first + HEADER.length
            val bodyEnd = last - FOOTER.length
            require(bodyStart < bodyEnd && pem.matchesAt(HEADER, first) && pem.matchesAt(FOOTER, bodyEnd)) {
                "Expected unencrypted PKCS#8 PEM"
            }
            val body = ByteArray(bodyEnd - bodyStart)
            val der =
                try {
                    var length = 0
                    for (index in bodyStart until bodyEnd) {
                        if (!pem[index].isPemWhitespace()) body[length++] = pem[index]
                    }
                    val encoded = body.copyOf(length)
                    try {
                        Base64.getDecoder().decode(encoded)
                    } catch (_: IllegalArgumentException) {
                        throw IllegalArgumentException("Invalid private key encoding")
                    } finally {
                        encoded.fill(0)
                    }
                } finally {
                    body.fill(0)
                }
            val key =
                try {
                    // Android's default RSA factory can discard the CRT interface on a valid PKCS#8 key.
                    JcaPEMKeyConverter().setProvider(pkcs8Provider).getPrivateKey(PrivateKeyInfo.getInstance(der)) as? RSAPrivateCrtKey
                } catch (_: Exception) {
                    null
                } finally {
                    der.fill(0)
                }
            requireNotNull(key) { "Invalid RSA private key" }
            validate(key)
            return key
        }

        private fun Byte.isPemWhitespace(): Boolean = toInt() in 9..13 || toInt() == 32

        private fun ByteArray.matchesAt(
            marker: String,
            offset: Int,
        ): Boolean = marker.indices.all { this[offset + it].toInt() == marker[it].code }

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
