package jp.ydog.kelpi.terminal

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal const val MAX_PNG_BYTES = 40 * 1024
private val signature = byteArrayOf(0x89.toByte(), 80, 78, 71, 13, 10, 26, 10)
private const val IHDR = 0x49484452
private const val IDAT = 0x49444154
private const val IEND = 0x49454e44

/** Match the installed bridge's bounded, metadata-free RGB/RGBA PNG subset without transforming the selected file. */
internal fun supportedTerminalPng(bytes: ByteArray): Boolean {
    if (bytes.size !in signature.size..MAX_PNG_BYTES || !signature.indices.all { bytes[it] == signature[it] }) return false
    val input = ByteBuffer.wrap(bytes)
    input.position(signature.size)
    val compressed = ByteArrayOutputStream()
    var height = 0
    var stride = 0
    while (input.remaining() >= 12) {
        val start = input.position()
        val length = input.int
        if (length !in 0..(input.remaining() - 8)) return false
        val type = input.int
        val data = input.position()
        val end = data + length
        val crc = CRC32().apply { update(bytes, start + 4, length + 4) }
        if (input.getInt(end) != crc.value.toInt()) return false
        when {
            start == signature.size -> {
                if (type != IHDR || length != 13) return false
                val width = input.int
                height = input.int
                val depth = input.get().toInt()
                val color = input.get().toInt()
                if (width !in 1..1024 || height !in 1..1024 || depth != 8 || color !in setOf(2, 6) ||
                    (input.get().toInt() or input.get().toInt() or input.get().toInt()) != 0
                ) {
                    return false
                }
                stride = 1 + width * if (color == 2) 3 else 4
            }

            type == IDAT -> {
                compressed.write(bytes, data, length)
            }

            type == IEND -> {
                return length == 0 && end + 4 == bytes.size && validScanlines(compressed.toByteArray(), height, stride)
            }

            else -> {
                return false
            }
        }
        input.position(end + 4)
    }
    return false
}

private fun validScanlines(
    packed: ByteArray,
    height: Int,
    stride: Int,
): Boolean {
    val inflater = Inflater()
    return try {
        inflater.setInput(packed)
        val row = ByteArray(stride)
        repeat(height) {
            var count = 0
            while (count < stride) {
                val read = inflater.inflate(row, count, stride - count)
                if (read == 0) return false
                count += read
            }
            if (row[0].toInt() !in 0..4) return false
        }
        inflater.inflate(row, 0, 1) == 0 && inflater.finished() && inflater.remaining == 0
    } catch (_: DataFormatException) {
        false
    } finally {
        inflater.end()
    }
}
