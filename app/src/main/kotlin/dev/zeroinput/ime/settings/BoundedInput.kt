package dev.zeroinput.ime.settings

import dev.zeroinput.ime.management.ImportDocument
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference

/** Closes the source before handing the caller a copy to wipe. */
internal fun InputStream.readBoundedBytesAndClose(maxBytes: Int, isCurrent: () -> Boolean = { true }): ByteArray {
    val pending = AtomicReference<InputStream?>(this)
    return try {
        ImportDocument(open = { checkNotNull(pending.getAndSet(null)) }).readBoundedBytesAndClose(maxBytes, isCurrent)
    } finally {
        // Admission or cancellation can fail before the reader takes ownership.
        pending.getAndSet(null)?.close()
    }
}

internal fun ImportDocument.readBoundedBytesAndClose(maxBytes: Int, isCurrent: () -> Boolean = { true }): ByteArray {
    require(maxBytes >= 0) { "Maximum byte count must not be negative" }
    return read(isCurrent, discard = { it.fill(0) }) { input -> input.readBoundedBytes(maxBytes, isCurrent) }
}

private fun InputStream.readBoundedBytes(maxBytes: Int, isCurrent: () -> Boolean): ByteArray {
    val output = WipingByteArrayOutputStream(minOf(maxBytes, DEFAULT_BUFFER_SIZE))
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0
    try {
        while (true) {
            check(isCurrent()) { "Import cancelled" }
            val wanted = minOf(buffer.size.toLong(), maxBytes.toLong() - total + 1).toInt()
            val count = read(buffer, 0, wanted)
            if (count == -1) break
            require(count in 1..wanted) { "Invalid input length" }
            if (count > maxBytes - total) throw BoundedInputTooLargeException(maxBytes)
            output.write(buffer, 0, count)
            total += count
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
