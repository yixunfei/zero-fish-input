package dev.zeroinput.ime.ai

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import dev.zeroinput.ai.api.AiAttachment
import dev.zeroinput.ai.api.AiLimits
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/** Reads only a user-granted document, with a hard cap even for lying providers. */
internal object AiAttachmentReader {
    fun read(
        resolver: ContentResolver,
        uri: Uri,
        cancellation: CancellationSignal = CancellationSignal(),
        maxBytes: Int = AiLimits.MAX_ATTACHMENT_BYTES,
        expectedMime: String? = null,
        stillValid: () -> Boolean = { true },
    ): AiAttachment {
        require(maxBytes in 1..AiLimits.MAX_ATTACHMENT_BYTES)
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        fun checkCurrent() {
            cancellation.throwIfCanceled()
            if (!stillValid()) throw CancellationException("Attachment read expired")
        }
        checkCurrent()
        val mime = resolver.getType(uri)?.lowercase()?.substringBefore(';')
            ?: throw IllegalArgumentException("Unknown attachment type")
        require(expectedMime == null || expectedMime == mime) { "Attachment type changed" }
        require(mime in setOf("text/plain", "image/jpeg", "image/png", "image/webp",
            "audio/wav", "audio/x-wav", "audio/mpeg", "audio/mp3"))
        val normalized = when (mime) {
            "audio/x-wav" -> "audio/wav"
            "audio/mp3" -> "audio/mpeg"
            else -> mime
        }
        checkCurrent()
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, cancellation)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }.orEmpty().takeWholeCodePoints(128).filterNot(Char::isISOControl).ifBlank { "attachment" }
        checkCurrent()
        val buffer = ByteArray(maxBytes + 1)
        try {
            var size = 0
            val descriptor = resolver.openAssetFileDescriptor(uri, "r", cancellation)
                ?: throw IllegalArgumentException("Attachment unavailable")
            // The stream owns the descriptor once opened. Either the cancel worker or the reader closes it.
            val input = try { checkCurrent(); descriptor.createInputStream() }
            catch (error: Exception) { runCatching { descriptor.close() }; throw error }
            val closed = AtomicBoolean()
            fun closeInput() { if (closed.compareAndSet(false, true)) input.close() }
            try {
                cancellation.setOnCancelListener { runCatching { closeInput() } }
                while (size < buffer.size) {
                    checkCurrent()
                    val count = input.read(buffer, size, buffer.size - size)
                    if (count < 0) break
                    require(count > 0)
                    size += count
                }
            } finally {
                cancellation.setOnCancelListener(null)
                closeInput()
            }
            checkCurrent()
            require(size in 1..maxBytes)
            val bytes = buffer.copyOf(size)
            return try { AiAttachment(normalized, bytes, name) }
                catch (error: Exception) { bytes.fill(0); throw error }
        } finally { buffer.fill(0) }
    }
}
