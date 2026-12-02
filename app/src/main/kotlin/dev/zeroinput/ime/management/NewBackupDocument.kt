package dev.zeroinput.ime.management

import android.content.ContentResolver
import android.net.Uri
import android.content.res.AssetFileDescriptor
import java.io.IOException

/** A provider failure after dispatch may leave a partial backup. Never reopen or retry it. */
internal class UncertainBackupWrite : IOException()

internal fun writeNewBackup(resolver: ContentResolver, uri: Uri, bytes: ByteArray, current: () -> Boolean) {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT && bytes.isNotEmpty())
    check(current())
    var dispatched = false
    try {
        val descriptor = resolver.openAssetFileDescriptor(uri, "rw") ?: throw IOException()
        descriptor.use { asset ->
            check(asset.declaredLength == AssetFileDescriptor.UNKNOWN_LENGTH && asset.startOffset == 0L)
            check(asset.parcelFileDescriptor.statSize == 0L)
            asset.createOutputStream().use { output ->
                check(current())
                dispatched = true
                output.write(bytes)
                output.flush()
                check(asset.parcelFileDescriptor.statSize == bytes.size.toLong())
            }
        }
        check(current())
    } catch (failure: Exception) {
        if (dispatched) throw UncertainBackupWrite()
        throw failure
    }
}
