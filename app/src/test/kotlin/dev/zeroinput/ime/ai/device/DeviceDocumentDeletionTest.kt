package dev.zeroinput.ime.ai.device

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ResolveInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import dev.zeroinput.ai.api.DeviceStage6Capability
import dev.zeroinput.ai.api.DeviceStage6Operation
import dev.zeroinput.ai.api.DeviceStage6OperationRequest
import dev.zeroinput.ai.api.DeviceStage6ResultStatus
import dev.zeroinput.ai.api.DeviceStage6Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class DeviceDocumentDeletionTest {
    private val selected = DocumentsContract.buildDocumentUri("public.documents", "sample")
    private val provider = Fixture()
    private var writeGranted = true
    private var valid = true
    private lateinit var platform: AndroidDeviceStage6Platform

    @Before fun registerSyntheticDocument() {
        val app = RuntimeEnvironment.getApplication()
        val info = ProviderInfo().apply {
            authority = selected.authority
            packageName = app.packageName
            name = Fixture::class.java.name
            exported = true
            enabled = true
            applicationInfo = ApplicationInfo(app.applicationInfo)
        }
        provider.attachInfo(app, info)
        ShadowContentResolver.registerProviderInternal(checkNotNull(info.authority), provider)
        shadowOf(app.packageManager).addResolveInfoForIntent(Intent(DocumentsContract.PROVIDER_INTERFACE),
            ResolveInfo().apply { providerInfo = info })
        assertTrue(DocumentsContract.isDocumentUri(app, selected))
        platform = AndroidDeviceStage6Platform(object : ContextWrapper(app) {
            override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int {
                val denied = modeFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0 && !writeGranted
                return if (uri != selected || denied) PackageManager.PERMISSION_DENIED else PackageManager.PERMISSION_GRANTED
            }
        })
    }

    @Test fun fileAndMediaUseTheDocumentOperationExactlyOnceForTheApprovedUri() {
        assertEquals(DeviceStage6ResultStatus.SUCCESS, delete())
        provider.mime = "image/png"
        assertEquals(DeviceStage6ResultStatus.SUCCESS, delete(DeviceStage6Capability.MEDIA, provider.mime))
        assertEquals(listOf(selected, selected), provider.deletions)
    }

    @Test fun readOnlyChangedOrMismatchedTargetsNeverReachDeletion() {
        provider.flags = Document.FLAG_SUPPORTS_WRITE
        assertEquals(DeviceStage6ResultStatus.REJECTED, delete())
        provider.flags = Document.FLAG_SUPPORTS_DELETE
        writeGranted = false
        assertEquals(DeviceStage6ResultStatus.REJECTED, delete())
        writeGranted = true
        assertEquals(DeviceStage6ResultStatus.REJECTED, delete(uri = "content://public.documents/document/other"))
        provider.mime = Document.MIME_TYPE_DIR
        assertEquals(DeviceStage6ResultStatus.REJECTED, delete())
        provider.mime = "text/plain"
        provider.afterMetadata = { writeGranted = false }
        assertEquals(DeviceStage6ResultStatus.REJECTED, delete())
        assertTrue(provider.deletions.isEmpty())
    }

    @Test fun cancellationDuringMetadataAndUncertainWriteNeverDispatchAFallback() {
        provider.afterMetadata = { valid = false }
        assertEquals(DeviceStage6ResultStatus.EXPIRED, delete())
        assertTrue(provider.deletions.isEmpty())
        valid = true
        provider.afterMetadata = {}
        provider.uncertain = true
        assertEquals(DeviceStage6ResultStatus.FAILED, delete())
        assertEquals(listOf(selected), provider.deletions)
    }

    private fun delete(capability: DeviceStage6Capability = DeviceStage6Capability.FILES,
        mime: String = "text/plain", uri: String = selected.toString()): DeviceStage6ResultStatus {
        val request = DeviceStage6OperationRequest("fixture", 1, "public.fixture", capability,
            DeviceStage6Operation.DELETE, DeviceStage6Target(capability, selected.toString()),
            mapOf("selected_uri" to uri, "selected_mime" to mime))
        return platform.execute(request, 0, { valid }, DeviceStage6Cancellation { it.run() }).status
    }

    private class Fixture : ContentProvider() {
        val deletions = mutableListOf<Uri>()
        var flags = Document.FLAG_SUPPORTS_DELETE
        var mime = "text/plain"
        var uncertain = false
        var afterMetadata: () -> Unit = {}
        override fun onCreate() = true
        override fun getType(uri: Uri) = mime
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val columns = checkNotNull(projection)
            return MatrixCursor(columns).apply {
                addRow(columns.map {
                    when (it) {
                        Document.COLUMN_FLAGS -> flags
                        Document.COLUMN_DOCUMENT_ID -> "sample"
                        Document.COLUMN_MIME_TYPE -> mime
                        else -> error("Unexpected metadata")
                    }
                })
                afterMetadata()
            }
        }
        @Suppress("DEPRECATION")
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
            assertEquals("android:deleteDocument", method)
            deletions.add(checkNotNull(extras?.getParcelable<Uri>("uri")))
            if (uncertain) throw IllegalStateException()
            return Bundle()
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            error("A document cannot be deleted through a generic provider operation")
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Unexpected write")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("Unexpected write")
    }
}
