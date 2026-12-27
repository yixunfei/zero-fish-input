package dev.zeroinput.ime.ai.device
import android.content.ContentProvider
import android.content.ContentValues
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.ContactsContract
import dev.zeroinput.ai.api.*
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28])
class DeviceRecordReadTest {
    private fun read(calendar: Boolean = false, missing: Boolean = false, end: Long? = null,
        email: String? = "a".repeat(127) + "😀"): DeviceStage6Result {
        val target = org.robolectric.RuntimeEnvironment.getApplication()
        val authority = if (calendar) CalendarContract.AUTHORITY else ContactsContract.AUTHORITY
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
                if (missing && uri != ContactsContract.Contacts.CONTENT_URI) return null
                return MatrixCursor(checkNotNull(projection)).apply {
                    when (uri) {
                        ContactsContract.Contacts.CONTENT_URI -> addRow(arrayOf<Any>(1L, "fixture"))
                        ContactsContract.CommonDataKinds.Email.CONTENT_URI -> if (email != null) addRow(arrayOf(email))
                        CalendarContract.Events.CONTENT_URI -> addRow(arrayOf<Any?>(2L, "fixture", 1000L, end))
                        else -> Unit
                    }
                }
            }
            override fun getType(uri: Uri): String = "text/plain"
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Unexpected fixture write")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("Unexpected fixture write")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Unexpected fixture write")
        }
        provider.attachInfo(target, android.content.pm.ProviderInfo().apply { this.authority = authority })
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(authority, provider)
        val cap = if (calendar) DeviceStage6Capability.CALENDAR else DeviceStage6Capability.CONTACTS
        val platform = AndroidDeviceStage6Platform(object : ContextWrapper(target) {
            override fun checkPermission(permission: String, pid: Int, uid: Int): Int = PackageManager.PERMISSION_GRANTED
        })
        val req = DeviceStage6OperationRequest("fixture", 1, "dev.zeroinput.fixture", cap, DeviceStage6Operation.READ,
            DeviceStage6Target(cap, "fixture"), if (calendar) mapOf("start_epoch_ms" to "1000") else emptyMap())
        return platform.execute(req, 0, { true }, DeviceStage6Cancellation { it.run() })
    }
    @Test fun missingDetailCursorsFailTheRead() {
        val value = read(missing = true)
        assertTrue(value.status == DeviceStage6ResultStatus.FAILED)
    }
    @Test fun contactFieldsEndAtCompleteCodePoints() {
        val value = read()
        assertTrue(value.status == DeviceStage6ResultStatus.SUCCESS && value.summary.endsWith("…"))
        assertTrue(read(email = "a".repeat(126) + "😀").summary.endsWith("😀"))
        assertEquals(DeviceStage6ResultStatus.SUCCESS, read(email = null).status)
    }
    @Test fun missingEndTimeStaysUnknown() {
        val value = read(calendar = true)
        assertTrue(value.status == DeviceStage6ResultStatus.SUCCESS && value.summary.contains("unknown"))
        assertTrue(read(calendar = true, end = 999).summary.contains("unknown"))
        assertTrue(read(calendar = true, end = 1500).summary.endsWith("1000 to 1500"))
    }
    @Test fun callLabelIdentifiesDialing() {
        val frame = DeviceScreenSnapshot("dev.zeroinput.fixture", 1, elements = emptyList())
        val call = DeviceActionCall("fixture", "place_call", frame.snapshotId, mapOf("phone_number" to "123"), 1)
        val description = DeviceAgentDescriptions().action(call, frame)
        assertTrue(description.contains("Place call") && description.contains("123"))
    }
}
