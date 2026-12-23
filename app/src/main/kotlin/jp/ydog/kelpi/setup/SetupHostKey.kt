package jp.ydog.kelpi.setup

import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

private const val MAX_LINE_LENGTH = 16384
private const val RSA = "ssh-rsa"
private val publicKeyLine = Regex("[ \\t]*$RSA[ \\t]+([A-Za-z0-9+/]+={0,2})(?:[ \\t]+.*)?")

internal data class SetupHostKey(
    private val encoded: String,
    val fingerprint: String,
) {
    fun blob(): ByteArray = Base64.getDecoder().decode(encoded)
}

internal fun parseSetupHostKey(text: String): SetupHostKey? {
    if (text.length > MAX_LINE_LENGTH) return null
    val line = if (text.endsWith("\r\n")) text.dropLast(2) else text.removeSuffix("\n")
    if (line.any { (it.isISOControl() && it != '\t') || it == '\u2028' || it == '\u2029' }) return null
    val encoded = publicKeyLine.matchEntire(line)?.groupValues?.get(1) ?: return null
    return try {
        val blob = Base64.getDecoder().decode(encoded)
        if (Base64.getEncoder().encodeToString(blob) != encoded || !validRsaBlob(blob)) return null
        SetupHostKey(encoded, SshHostKey.fromBlob(blob).fingerprint)
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: GeneralSecurityException) {
        null
    }
}

private fun validRsaBlob(blob: ByteArray): Boolean {
    val buffer = ByteBuffer.wrap(blob)

    fun readString(): ByteArray? {
        if (buffer.remaining() < Int.SIZE_BYTES) return null
        val length = buffer.int
        if (length !in 1..buffer.remaining()) return null
        return ByteArray(length).also { buffer.get(it) }
    }

    fun readPositiveMpint(): BigInteger? {
        val bytes = readString() ?: return null
        if (bytes[0] == 0.toByte() && (bytes.size == 1 || bytes[1] >= 0)) return null
        return BigInteger(bytes).takeIf { it.signum() > 0 }
    }

    if (readString()?.contentEquals(RSA.toByteArray(Charsets.US_ASCII)) != true) return false
    val exponent = readPositiveMpint() ?: return false
    val modulus = readPositiveMpint() ?: return false
    if (buffer.hasRemaining() || modulus.bitLength() !in 2048..8192 || !modulus.testBit(0)) return false
    if (exponent <= BigInteger.ONE || exponent >= modulus || !exponent.testBit(0)) return false
    KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
    return true
}
