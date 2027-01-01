package dev.zeroinput.ime.ai.device

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.scale
import dev.zeroinput.ai.api.DeviceAgentLimits
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One platform callback owns its buffer even if the waiting task has already expired. */
internal class DeviceScreenshotCapture(
    private val current: () -> Boolean,
    private val copyForRedaction: (Bitmap) -> Bitmap? = { it.copy(Bitmap.Config.ARGB_8888, true) },
) {
    private val completed = CountDownLatch(1)
    private var result: ByteArray? = null
    val finished get() = completed.count == 0L

    fun success(cropBounds: Rect, redactions: List<Rect>, read: () -> Bitmap?, release: () -> Unit) {
        var encoded: ByteArray? = null
        var approved = false
        try {
            if (finished || !current()) return
            val bitmap = read() ?: return
            encoded = encode(bitmap, cropBounds, redactions) ?: return
            approved = current()
        } catch (_: RuntimeException) {
            // A platform buffer or conversion may become unusable after dispatch.
        } catch (_: OutOfMemoryError) {
            // Allocation failures must not substitute an unmasked frame.
        } finally {
            if (!approved) encoded?.fill(0)
            runCatching { release() }
            finish(if (approved) encoded else null)
        }
    }

    fun fail() = finish(null)

    @Synchronized
    private fun finish(bytes: ByteArray?) {
        if (finished) bytes?.fill(0)
        else {
            result = bytes
            completed.countDown()
        }
    }

    fun await(): ByteArray? {
        val done = try {
            completed.await(1_500L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        val bytes = synchronized(this) {
            if (!done) fail()
            result.also { result = null }
        } ?: return null
        val valid = try { done && current() } catch (_: RuntimeException) { false }
        if (valid) return bytes
        bytes.fill(0)
        return null
    }

    private fun encode(bitmap: Bitmap, cropBounds: Rect, redactions: List<Rect>): ByteArray? {
        var cropped: Bitmap? = null
        var redacted: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val bounds = Rect(cropBounds)
            if (!bounds.intersect(0, 0, bitmap.width, bitmap.height) || bounds.isEmpty) return null
            if (bounds.left != 0 || bounds.top != 0 || bounds.right != bitmap.width || bounds.bottom != bitmap.height) {
                cropped = Bitmap.createBitmap(bitmap, bounds.left, bounds.top, bounds.width(), bounds.height())
            }
            val base = cropped ?: bitmap
            val masked = if (redactions.isEmpty()) base else {
                val copy = copyForRedaction(base) ?: return null
                if (copy === base || copy === bitmap) return null
                redacted = copy
                val canvas = Canvas(copy)
                val paint = Paint().apply { color = 0xff000000.toInt() }
                redactions.forEach { original ->
                    val safe = Rect(original).apply { offset(-bounds.left, -bounds.top) }
                    if (safe.intersect(0, 0, copy.width, copy.height)) canvas.drawRect(safe, paint)
                }
                copy
            }
            val pixels = masked.width.toLong() * masked.height
            if (pixels > DeviceAgentLimits.MAX_SCREENSHOT_PIXELS) {
                val scale = kotlin.math.sqrt(DeviceAgentLimits.MAX_SCREENSHOT_PIXELS.toDouble() / pixels)
                scaled = masked.scale(
                    (masked.width * scale).toInt().coerceAtLeast(1),
                    (masked.height * scale).toInt().coerceAtLeast(1),
                    filter = true,
                )
            }
            val jpeg = compress(scaled ?: masked) ?: return null
            if (jpeg.size <= DeviceAgentLimits.MAX_SCREENSHOT_BYTES) jpeg else null.also { jpeg.fill(0) }
        } finally {
            // Avoid allocating a collection while unwinding a failed bitmap allocation.
            if (scaled !== redacted && scaled !== cropped && scaled !== bitmap) runCatching { scaled?.recycle() }
            runCatching { redacted?.recycle() }
            if (cropped !== bitmap) runCatching { cropped?.recycle() }
            runCatching { bitmap.recycle() }
        }
    }

    private fun compress(bitmap: Bitmap): ByteArray? {
        val output = WipingByteArrayOutputStream()
        return try {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 72, output)) null else output.toByteArray()
        } finally { output.wipe() }
    }

    private class WipingByteArrayOutputStream : ByteArrayOutputStream() {
        fun wipe() {
            buf.fill(0)
            reset()
        }
    }
}
