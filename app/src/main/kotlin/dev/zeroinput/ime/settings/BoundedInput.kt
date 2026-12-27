package dev.zeroinput.ime.settings

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Closes the source before handing the caller a copy to wipe. */
internal fun InputStream.readBoundedBytesAndClose(maxBytes: Int, isCurrent: () -> Boolean = { true }): ByteArray {
    require(maxBytes >= 0) { "Maximum byte count must not be negative" }
    val output = WipingByteArrayOutputStream(minOf(maxBytes, DEFAULT_BUFFER_SIZE))
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    try {
        use { input ->
            while (true) {
                check(isCurrent()) { "Import cancelled" }
                val wanted = minOf(buffer.size.toLong(), maxBytes.toLong() - total + 1).toInt()
                val count = input.read(buffer, 0, wanted)
                if (count == -1) break
                require(count in 1..wanted) { "Invalid input length" }
                if (count > maxBytes - total) throw BoundedInputTooLargeException(maxBytes)
                output.write(buffer, 0, count)
                total += count
            }
        }
        check(isCurrent()) { "Import cancelled" }
        return output.toByteArray()
    } finally {
        buffer.fill(0)
        output.clear()
    }
}

/** The source exceeded the caller's explicit byte budget. */
internal class BoundedInputTooLargeException(val maxBytes: Int) : IOException()

private class WipingByteArrayOutputStream(capacity: Int) : ByteArrayOutputStream(capacity) {
    fun clear() {
        buf.fill(0)
        reset()
    }
}
