package dev.zeroinput.ime.testing

import android.content.ContentResolver
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.util.UUID

/** A test-owned, unpublished document. Exercise the same content URI contract as a real picker. */
@RequiresApi(Build.VERSION_CODES.Q)
internal class PickerDocumentFixture(private val resolver: ContentResolver, extension: String) : AutoCloseable {
    val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "public-fixture-${UUID.randomUUID()}.$extension")
        put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }))

    fun writeBytes(bytes: ByteArray) {
        checkNotNull(resolver.openOutputStream(uri)).use { it.write(bytes) }
    }

    override fun close() {
        check(resolver.delete(uri, null, null) == 1)
    }
}
