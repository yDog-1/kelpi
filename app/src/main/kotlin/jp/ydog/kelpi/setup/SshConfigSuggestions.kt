package jp.ydog.kelpi.setup

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

internal data class SshConfigSuggestion(
    val alias: String,
    val host: String,
    val port: String,
    val username: String,
)

private const val MAX_CONFIG_BYTES = 65536
private val configLine = Regex("^([A-Za-z]+)[ \\t]+([^\\s#]+)(?:[ \\t]+#.*)?$")
private val keyword = Regex("^[A-Za-z]+")
private val aliasPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,252}")
private val userPattern = Regex("[A-Za-z0-9_][A-Za-z0-9._-]{0,63}")
private val portPattern = Regex("[0-9]{1,5}")

internal fun loadSshConfigSuggestions(open: () -> InputStream): List<SshConfigSuggestion>? =
    try {
        open().use(::readSshConfigSuggestions)
    } catch (_: java.io.IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

internal fun readSshConfigSuggestions(input: InputStream): List<SshConfigSuggestion> {
    val bytes = ByteArray(MAX_CONFIG_BYTES + 1)
    var count = 0
    while (count < bytes.size) {
        val read = input.read(bytes, count, bytes.size - count)
        if (read < 0) break
        if (read == 0) return emptyList()
        count += read
    }
    if (count > MAX_CONFIG_BYTES) return emptyList()
    val text =
        Charsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, 0, count))
            .toString()
    return parseSshConfigSuggestions(text)
}

internal fun parseSshConfigSuggestions(text: String): List<SshConfigSuggestion> {
    if (text.length > MAX_CONFIG_BYTES || '\u0000' in text) return emptyList()
    val lines = text.split('\n')
    if (lines.size > 2000) return emptyList()

    data class Block(
        val alias: String,
        val values: MutableMap<String, String> = mutableMapOf(),
        var valid: Boolean = true,
    )
    val blocks = mutableListOf<Block>()
    var block: Block? = null
    for (raw in lines) {
        val line = raw.removeSuffix("\r").trim(' ', '\t')
        if (line.isEmpty() || line.startsWith('#')) continue
        val match = configLine.matchEntire(line)
        val key = keyword.find(line)?.value?.lowercase()
        if (key == "include" || key == "match") return emptyList()
        if (key == "host") {
            val alias = match?.groupValues?.get(2) ?: return emptyList()
            if (!aliasPattern.matches(alias)) return emptyList()
            block = Block(alias)
            blocks.add(block)
            if (blocks.size > 200) return emptyList()
        } else {
            val current = block ?: return emptyList()
            if (match == null || key !in setOf("hostname", "port", "user") || key in current.values) {
                current.valid = false
            } else {
                current.values[key!!] = match.groupValues[2]
            }
        }
    }
    val counts = blocks.groupingBy { it.alias.lowercase() }.eachCount()
    return blocks.mapNotNull { item ->
        val host = item.values["hostname"] ?: item.alias
        val port = item.values["port"] ?: "22"
        val username = item.values["user"] ?: ""
        if (!item.valid || counts[item.alias.lowercase()] != 1 || !aliasPattern.matches(host) ||
            !isSetupHostAddress(host) || !portPattern.matches(port) || port.toIntOrNull() !in 1..65535 ||
            (username.isNotEmpty() && !userPattern.matches(username))
        ) {
            null
        } else {
            SshConfigSuggestion(item.alias, host, port, username)
        }
    }
}

internal fun SetupDraft.applySuggestion(suggestion: SshConfigSuggestion) {
    host = suggestion.host
    port = suggestion.port
    username = suggestion.username
}
