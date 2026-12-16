package jp.ydog.kelpi.setup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.kelpi.hoststorage.StructuredTerminalAddress
import jp.ydog.kelpi.keys.SshKey

private data class HostIdentity(
    val address: String,
    val port: Int,
    val key: SshHostKey,
)

internal class SetupDraft(
    private val hasTerminalRenderer: Boolean,
) {
    private var addressText by mutableStateOf("")
    private var portText by mutableStateOf("22")
    private var pin by mutableStateOf<Pair<String, SshHostKey?>>("" to null)
    private var verifiedHost by mutableStateOf<HostIdentity?>(null)

    var host: String
        get() = addressText
        set(value) {
            addressText = value
            retainCurrentVerification()
        }
    var port: String
        get() = portText
        set(value) {
            portText = value
            retainCurrentVerification()
        }
    var hostKey: String
        get() = pin.first
        set(value) {
            pin = value to parseSetupHostKey(value)
            retainCurrentVerification()
        }
    var structuredTerminal by mutableStateOf("")
    var username by mutableStateOf("")
    var credential by mutableStateOf<SshKey?>(null)
    var confirmed: Boolean
        get() = verifiedHost?.let { it == currentHost() } == true
        set(value) {
            verifiedHost = if (value) currentHost() else null
        }

    fun hostKeyPreview(): SshHostKey? = pin.second

    fun validate(): SetupValidation = SetupInput.validate(this, hasTerminalRenderer)

    fun consume(): SetupInput? {
        val input = (validate() as? SetupValidation.Valid)?.value ?: return null
        credential = null
        return input
    }

    private fun currentHost(): HostIdentity? {
        val address = parseHost() ?: return null
        val port = parsePort() ?: return null
        val key = hostKeyPreview() ?: return null
        return HostIdentity(address, port, key)
    }

    private fun retainCurrentVerification() {
        if (!confirmed) verifiedHost = null
    }

    fun parseHost(): String? = host.trim().takeIf(::isSetupHostAddress)

    fun parsePort(): Int? = port.toIntOrNull()?.takeIf { it in 1..65535 }
}

internal enum class SetupField { Host, Port, Username, HostKey, Credential, Confirmation, StructuredTerminal }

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
    val structuredTerminal: StructuredTerminalAddress?,
) {
    companion object {
        fun validate(
            draft: SetupDraft,
            hasTerminalRenderer: Boolean,
        ): SetupValidation {
            val errors = mutableSetOf<SetupField>()
            val host = draft.parseHost()
            val username = draft.username.trim()
            val port = draft.parsePort()
            val pin = draft.hostKeyPreview()
            val credential = draft.credential
            val terminalText = draft.structuredTerminal.trim()
            val terminal = if (terminalText.isEmpty()) null else runCatching { StructuredTerminalAddress(terminalText) }.getOrNull()
            if (terminal == null && (!hasTerminalRenderer || terminalText.isNotEmpty())) errors += SetupField.StructuredTerminal
            if (host == null) errors += SetupField.Host
            if (port == null) errors += SetupField.Port
            if (username.length !in 1..1024 || username.any { it.isWhitespace() || it.isISOControl() || it in "@:" }) {
                errors += SetupField.Username
            }
            if (pin == null) errors += SetupField.HostKey
            if (credential == null) errors += SetupField.Credential
            if (!draft.confirmed) errors += SetupField.Confirmation
            if (errors.isNotEmpty()) return SetupValidation.Invalid(errors)
            return SetupValidation.Valid(SetupInput(host!!, port!!, username, pin!!, credential!!, terminal))
        }
    }
}
