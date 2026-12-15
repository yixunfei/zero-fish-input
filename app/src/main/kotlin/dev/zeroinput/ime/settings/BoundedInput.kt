package dev.zeroinput.ime.settings

import java.io.ByteArrayOutputStream
import java.io.InputStream

internal fun InputStream.readBoundedBytes(maxBytes: Int, isCurrent: () -> Boolean = { true }): ByteArray {
    require(maxBytes >= 0) { "Maximum byte count must not be negative" }
    val output = WipingByteArrayOutputStream(minOf(maxBytes, DEFAULT_BUFFER_SIZE))
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    try {
        while (true) {
            check(isCurrent()) { "Import cancelled" }
            val wanted = minOf(buffer.size.toLong(), maxBytes.toLong() - total + 1).toInt()
            val count = read(buffer, 0, wanted)
            if (count == -1) break
            require(count in 1..wanted && count <= maxBytes - total) { "Invalid input length" }
            output.write(buffer, 0, count)
            total += count
        }
        return output.toByteArray()
    } finally {
        buffer.fill(0)
        output.clear()
    }
}

private class WipingByteArrayOutputStream(capacity: Int) : ByteArrayOutputStream(capacity) {
    fun clear() {
        buf.fill(0)
        reset()
    }
}
