package jp.ydog.kelpi.setup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import jp.ydog.herdr.kt.transport.ssh.SshHostKey
import jp.ydog.kelpi.host.SetupInput
import jp.ydog.kelpi.keys.SshKey

private data class HostIdentity(
    val address: String,
    val port: Int,
    val key: SetupHostKey,
)

internal class SetupDraft {
    private var addressText by mutableStateOf("")
    private var portText by mutableStateOf("22")
    private var pin by mutableStateOf<Pair<String, SetupHostKey?>>("" to null)
    private var verifiedHost by mutableStateOf<HostIdentity?>(null)
    val hostKeyCheck = HostKeyCheck()

    var host: String
        get() = addressText
        set(value) {
            if (addressText != value) hostKeyCheck.cancel()
            addressText = value
            retainCurrentVerification()
        }
    var port: String
        get() = portText
        set(value) {
            if (portText != value) hostKeyCheck.cancel()
            portText = value
            retainCurrentVerification()
        }
    var hostKey: String
        get() = pin.first
        set(value) {
            pin = value to parseSetupHostKey(value)
            retainCurrentVerification()
        }
    private var useManualPin by mutableStateOf(false)
    var manualPin: Boolean
        get() = useManualPin
        set(value) {
            if (useManualPin != value) hostKeyCheck.cancel()
            useManualPin = value
        }
    var username by mutableStateOf("")
    var credential by mutableStateOf<SshKey?>(null)
    var confirmed: Boolean
        get() = verifiedHost?.let { it == currentHost() } == true
        set(value) {
            verifiedHost = if (value) currentHost() else null
        }

    fun hostKeyPreview(): SetupHostKey? = pin.second

    fun validate(): SetupValidation = validateSetup(this)

    fun consume(): SetupInput? {
        val input = (validate() as? SetupValidation.Valid)?.value ?: return null
        credential = null
        return input
    }

    fun endpointToProbe(): SshEndpoint? {
        if (manualPin || connectionErrors().isNotEmpty()) return null
        return SshEndpoint(checkNotNull(parseHost()), checkNotNull(parsePort()))
    }

    fun startHostKeyCheck(): HostKeyAttempt? = endpointToProbe()?.let(hostKeyCheck::start)

    /** Only called by the approval action; observing or dismissing the dialog never creates setup input. */
    fun approve(
        attempt: HostKeyAttempt,
        key: SshHostKey,
    ): SetupInput? {
        if (attempt.endpoint != endpointToProbe()) return null
        val observation = hostKeyCheck.approve(attempt, key) ?: return null
        val input =
            SetupInput(
                observation.endpoint.host,
                observation.endpoint.port,
                username.trim(),
                observation.key.blob(),
                checkNotNull(credential),
            )
        credential = null
        return input
    }

    fun connectionErrors(): Set<SetupField> =
        buildSet {
            if (parseHost() == null) add(SetupField.Host)
            if (parsePort() == null) add(SetupField.Port)
            val user = username.trim()
            if (user.length !in 1..1024 || user.any { it.isWhitespace() || it.isISOControl() || it in "@:" }) add(SetupField.Username)
            if (credential == null) add(SetupField.Credential)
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

internal enum class SetupField { Host, Port, Username, HostKey, Credential, Confirmation }

internal sealed interface SetupValidation {
    data class Valid(
        val value: SetupInput,
    ) : SetupValidation

    data class Invalid(
        val errors: Set<SetupField>,
    ) : SetupValidation
}

private fun validateSetup(draft: SetupDraft): SetupValidation {
    val errors = draft.connectionErrors().toMutableSet()
    val host = draft.parseHost()
    val username = draft.username.trim()
    val port = draft.parsePort()
    val pin = draft.hostKeyPreview()
    val credential = draft.credential
    if (pin == null) errors += SetupField.HostKey
    if (!draft.confirmed) errors += SetupField.Confirmation
    if (errors.isNotEmpty()) return SetupValidation.Invalid(errors)
    return SetupValidation.Valid(
        SetupInput(host!!, port!!, username, pin!!.blob(), credential!!),
    )
}
