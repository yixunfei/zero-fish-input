package dev.zeroinput.ime.management

import android.net.Uri

internal fun fixtureBackupDocument(file: java.io.File, onOpen: () -> Unit = {}): Uri = fixtureDocument(file, "rw", onOpen)

internal fun fixtureImportDocument(bytes: ByteArray, onOpen: () -> Unit = {}): Uri {
    val root = org.robolectric.RuntimeEnvironment.getApplication().cacheDir
    val file = java.io.File.createTempFile("public-test-", ".bin", root)
    file.writeBytes(bytes)
    return fixtureDocument(file, "r", onOpen)
}

private fun fixtureDocument(file: java.io.File, expectedMode: String, onOpen: () -> Unit): Uri {
    val authority = "public-backup-test"
    val provider = object : android.content.ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor {
            check(mode == expectedMode)
            onOpen()
            val flags = if (mode == "rw") android.os.ParcelFileDescriptor.MODE_READ_WRITE
                else android.os.ParcelFileDescriptor.MODE_READ_ONLY
            return android.os.ParcelFileDescriptor.open(file, flags)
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
