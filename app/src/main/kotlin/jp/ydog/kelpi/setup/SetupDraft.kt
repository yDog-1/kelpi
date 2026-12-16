package jp.ydog.kelpi.setup

import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.kelpi.keys.SshKey
import java.nio.ByteBuffer
import java.util.Base64

internal class SetupDraft {
    var host: String = ""
        set(value) {
            if (field != value) confirmed = false
            field = value
        }
    var port: String = "22"
        set(value) {
            if (field != value) confirmed = false
            field = value
        }
    var username: String = ""
    var hostKey: String = ""
        set(value) {
            if (field != value) confirmed = false
            field = value
        }
    var credential: SshKey? = null
    var confirmed: Boolean = false

    fun hostKeyPreview(): SshHostKey? {
        if (hostKey.length > 16384) return null
        val parts = hostKey.trim().split(Regex("\\s+"), limit = 3)
        if (parts.size < 2) return null
        return try {
            val blob = Base64.getDecoder().decode(parts[1])
            val key = SshHostKey.fromBlob(blob)
            if (key.algorithm == parts[0] && validKeyBlob(blob, key.algorithm)) key else null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun validate(): SetupValidation = SetupInput.validate(this)
}

private fun validKeyBlob(
    blob: ByteArray,
    algorithm: String,
): Boolean {
    val buffer = ByteBuffer.wrap(blob)

    fun string(): ByteArray? {
        if (buffer.remaining() < 4) return null
        val length = buffer.int
        if (length < 0 || length > buffer.remaining()) return null
        return ByteArray(length).also { buffer.get(it) }
    }

    fun positiveInteger(value: ByteArray?): Boolean =
        value != null && value.isNotEmpty() && value[0] >= 0 && value.any { it != 0.toByte() } &&
            (value.size == 1 || value[0] != 0.toByte() || value[1] < 0)

    if (string()?.toString(Charsets.US_ASCII) != algorithm) return false
    val valid =
        when (algorithm) {
            "ssh-rsa" -> positiveInteger(string()) && positiveInteger(string())
            "ssh-ed25519" -> string()?.size == 32
            "ecdsa-sha2-nistp256", "ecdsa-sha2-nistp384", "ecdsa-sha2-nistp521" -> {
                val curve = algorithm.removePrefix("ecdsa-sha2-")
                val size =
                    when (curve) {
                        "nistp256" -> 65
                        "nistp384" -> 97
                        else -> 133
                    }
                val name = string()?.toString(Charsets.US_ASCII)
                val point = string()
                name == curve && point?.size == size && point[0] == 4.toByte()
            }
            else -> false
        }
    return valid && !buffer.hasRemaining()
}

internal enum class SetupField { Host, Port, Username, HostKey, Credential, Confirmation }

internal sealed interface SetupValidation {
    data class Valid(
        val value: SetupInput,
    ) : SetupValidation

    data class Invalid(
        val errors: Set<SetupField>,
    ) : SetupValidation
}

internal class SetupInput private constructor(
    val host: String,
    val port: Int,
    val username: String,
    val hostKey: SshHostKey,
    val credential: SshKey,
) {
    companion object {
        fun validate(draft: SetupDraft): SetupValidation {
            val errors = mutableSetOf<SetupField>()
            val host = draft.host.trim()
            val username = draft.username.trim()
            val port = draft.port.toIntOrNull()
            val pin = draft.hostKeyPreview()
            val credential = draft.credential
            if (host.isEmpty() || host.length > 1024 || host.any { it.isWhitespace() || it.isISOControl() }) {
                errors += SetupField.Host
            }
            if (port == null || port !in 1..65535) errors += SetupField.Port
            if (username.isEmpty() || username.length > 1024 || username.any { it.isWhitespace() || it.isISOControl() }) {
                errors += SetupField.Username
            }
            if (pin == null) errors += SetupField.HostKey
            if (credential == null) errors += SetupField.Credential
            if (!draft.confirmed) errors += SetupField.Confirmation
            if (errors.isNotEmpty()) return SetupValidation.Invalid(errors)
            return SetupValidation.Valid(SetupInput(host, port!!, username, pin!!, credential!!))
        }
    }
}
