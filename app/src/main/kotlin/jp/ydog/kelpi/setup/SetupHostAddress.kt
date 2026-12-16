package jp.ydog.kelpi.setup

import java.net.URI
import java.net.URISyntaxException

private val ipv6Characters = Regex("[0-9a-fA-F:.]+")
private val dnsLabel = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")

internal fun isSetupHostAddress(host: String): Boolean {
    if (host.length !in 1..254) return false
    if (':' in host) {
        if (!ipv6Characters.matches(host)) return false
        // URI validates the literal without resolving it. The brackets are not part of the input.
        return try {
            URI("ssh://[$host]").host != null
        } catch (_: URISyntaxException) {
            false
        }
    }
    val name = host.removeSuffix(".")
    val labels = name.split('.')
    if (name.all { it in '0'..'9' || it == '.' }) {
        return host == name && labels.size == 4 &&
            labels.all {
                it.toIntOrNull()?.let { octet -> octet in 0..255 } == true && (it.length == 1 || !it.startsWith('0'))
            }
    }
    return name.length <= 253 && labels.all(dnsLabel::matches)
}
