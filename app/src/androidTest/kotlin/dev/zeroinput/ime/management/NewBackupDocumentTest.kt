package dev.zeroinput.ime.management

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

@SdkSuppress(minSdkVersion = 29)
class NewBackupDocumentTest {
    @Test fun providerOpenCanRevokeThePageWithoutTruncatingOldOrEmptyFiles() {
        val directory = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val file = File.createTempFile("public-backup-", ".bin", directory)
        try {
            val uri = Uri.parse("content://public-backup/test")
            var current = true
            var revokeOnOpen = false
            var declared = AssetFileDescriptor.UNKNOWN_LENGTH
            var opens = 0
            val resolver = ContentResolver.wrap(object : ContentProvider() {
                override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
                    opens++
                    val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
                    if (revokeOnOpen) current = false
                    return AssetFileDescriptor(fd, 0L, declared)
                }
                override fun onCreate() = true
                override fun getType(uri: Uri) = "application/octet-stream"
                override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
                override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            })
            val replacement = byteArrayOf(8, 9)
            for (original in listOf(byteArrayOf(3, 4), byteArrayOf())) {
                file.writeBytes(original)
                current = true
                revokeOnOpen = true
                assertThrows(IllegalStateException::class.java) { writeNewBackup(resolver, uri, replacement) { current } }
                assertArrayEquals(original, file.readBytes())
            }
            current = true
            revokeOnOpen = false
            for (length in listOf(0L, 1L)) {
                declared = length
                assertThrows(IllegalStateException::class.java) { writeNewBackup(resolver, uri, replacement) { current } }
                assertEquals(0L, file.length())
            }
            declared = AssetFileDescriptor.UNKNOWN_LENGTH
            writeNewBackup(resolver, uri, replacement) { current }
            assertArrayEquals(replacement, file.readBytes())
            assertEquals(5, opens)
            file.writeBytes(byteArrayOf())
            assertThrows(UncertainBackupWrite::class.java) {
                writeNewBackup(resolver, uri, replacement) { file.length() == 0L }
            }
            assertArrayEquals(replacement, file.readBytes())
            assertEquals(6, opens)
        } finally { file.delete() }
    }
}
