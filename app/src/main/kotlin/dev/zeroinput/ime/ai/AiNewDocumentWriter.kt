package dev.zeroinput.ime.ai

import android.content.ContentResolver
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.CancellationSignal

/** Write once on the same non-truncating descriptor whose emptiness was checked. */
internal object AiNewDocumentWriter {
    enum class Result { SAVED, FAILED, UNCERTAIN }

    fun write(
        resolver: ContentResolver,
        uri: Uri,
        bytes: ByteArray,
        signal: CancellationSignal,
        current: () -> Boolean,
        beforeWrite: () -> Boolean,
    ): Result {
        var dispatched = false
        return try {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT && bytes.size in 1..65_536)
            check(current())
            signal.throwIfCanceled()
            val descriptor = resolver.openAssetFileDescriptor(uri, "rw", signal) ?: error("Document unavailable")
            signal.setOnCancelListener { runCatching { descriptor.close() } }
            descriptor.use { asset ->
                require(asset.declaredLength == AssetFileDescriptor.UNKNOWN_LENGTH && asset.startOffset == 0L)
                require(asset.parcelFileDescriptor.statSize == 0L)
                asset.createOutputStream().use { stream ->
                    check(current())
                    signal.throwIfCanceled()
                    check(beforeWrite())
                    dispatched = true
                    stream.write(bytes)
                    stream.flush()
                    check(asset.parcelFileDescriptor.statSize == bytes.size.toLong())
                }
            }
            check(current())
            signal.throwIfCanceled()
            Result.SAVED
        } catch (_: Exception) {
            if (dispatched) Result.UNCERTAIN else Result.FAILED
        } finally {
            signal.setOnCancelListener(null)
        }
    }
}
