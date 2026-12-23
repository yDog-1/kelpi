package jp.ydog.kelpi.host

private const val TERMINAL_SYMBOLS = "0123456789bcdfghjkmnpqrstvwxyz"

@JvmInline
value class StructuredTerminalAddress(
    val value: String,
) {
    init {
        val parts = value.split('/')
        require(parts.size in 1..2 && (parts.size == 1 || validMachine(parts[0])))
        val id = parts.last()
        require(isTerminalIdShaped(id))
        var number = (id[1] - '1').toLong()
        var before = 0L
        var size = 9L
        for (i in 2 until id.length) {
            number = number * TERMINAL_SYMBOLS.length + TERMINAL_SYMBOLS.indexOf(id[i])
            before += size
            require(before + number + 1 <= UInt.MAX_VALUE.toLong())
            size *= TERMINAL_SYMBOLS.length
        }
    }

    private fun isTerminalIdShaped(id: String): Boolean =
        id.length >= 2 && id[0] == 't' && id[1] in '1'..'9' && (2 until id.length).all { id[it] in TERMINAL_SYMBOLS }

    // Core's 32 lowercase hex route IDs also satisfy its machine name grammar.
    private fun validMachine(machine: String): Boolean =
        machine.length in 1..32 &&
            (machine[0] in 'a'..'z' || machine[0] in '0'..'9') &&
            machine.all { it in 'a'..'z' || it in '0'..'9' || it in "-_." } &&
            !isTerminalIdShaped(machine)
}
