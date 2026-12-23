package jp.ydog.kelpi.host

import jp.ydog.kelpi.keys.SshKey

/** Validated setup data, including the credential transferred from the setup draft. */
internal class SetupInput internal constructor(
    val host: String,
    val port: Int,
    val username: String,
    hostKey: ByteArray,
    val credential: SshKey,
    val structuredTerminal: StructuredTerminalAddress?,
) {
    private val pin = hostKey.copyOf()

    fun hostKeyBlob(): ByteArray = pin.copyOf()
}
