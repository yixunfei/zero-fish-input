package dev.zeroinput.ime.management

import android.net.Uri

internal fun fixtureBackupDocument(file: java.io.File): Uri {
    val authority = "public-backup-test"
    val provider = object : android.content.ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor {
            check(mode == "rw")
            return android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_WRITE)
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): android.database.Cursor? = null
        override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null
        override fun update(uri: Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    }
    provider.attachInfo(org.robolectric.RuntimeEnvironment.getApplication(),
        android.content.pm.ProviderInfo().apply { this.authority = authority })
    org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(authority, provider)
    return Uri.parse("content://$authority/fixture")
}
