package dev.zeroinput.ime.ai.device

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Process
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import dev.zeroinput.ai.api.AiAttachment
import dev.zeroinput.ai.api.AiLimits
import dev.zeroinput.ai.api.DeviceStage6Capability
import dev.zeroinput.ai.api.DeviceStage6Operation
import dev.zeroinput.ai.api.DeviceStage6OperationRequest
import dev.zeroinput.ai.api.DeviceStage6Result
import dev.zeroinput.ai.api.DeviceStage6ResultStatus
import dev.zeroinput.ai.api.DeviceStage6ToolCatalog
import dev.zeroinput.ime.ai.AiAttachmentReader
import dev.zeroinput.ime.ai.takeWholeCodePoints

/** Android adapter for direct, target-scoped stage 6 operations. */
internal class AndroidDeviceStage6Platform(private val context: Context) : DeviceStage6Platform {
    private val resolver: ContentResolver = context.contentResolver

    override fun execute(
        request: DeviceStage6OperationRequest,
        maxAttachmentBytes: Int,
        stillValid: () -> Boolean,
        cancellation: DeviceStage6Cancellation,
    ): DeviceStage6Result {
        val valid = { !cancellation.isCancelled && stillValid() }
        if (!valid()) return expired()
        return try {
            DeviceStage6Queries(resolver, cancellation, valid).use { queries ->
                dispatch(request, maxAttachmentBytes, valid, cancellation, queries)
            }
        } catch (_: android.os.OperationCanceledException) {
            expired()
        }
    }

    private fun dispatch(
        request: DeviceStage6OperationRequest,
        maxAttachmentBytes: Int,
        stillValid: () -> Boolean,
        cancellation: DeviceStage6Cancellation,
        queries: DeviceStage6Queries,
    ): DeviceStage6Result {
        if (recordPermissions(request.capability, request.operation).any { !hasPermission(it) }) {
            return rejected("Required record permission is unavailable")
        }
        return when (request.capability) {
            DeviceStage6Capability.FILES, DeviceStage6Capability.MEDIA ->
                selectedItem(request, maxAttachmentBytes, stillValid, cancellation, queries)
            DeviceStage6Capability.SYSTEM_SETTINGS -> settings(request, stillValid)
            DeviceStage6Capability.NOTIFICATIONS -> notifications(request, stillValid)
            DeviceStage6Capability.SMS -> sms(request, stillValid, queries)
            DeviceStage6Capability.TELEPHONY -> telephony(request, stillValid, queries)
            DeviceStage6Capability.CONTACTS -> contacts(request, stillValid, queries)
            DeviceStage6Capability.CALENDAR -> calendar(request, stillValid, queries)
            DeviceStage6Capability.CAMERA -> if (hasPermission(Manifest.permission.CAMERA)) {
                DeviceStage6SensorCapture.camera(context, maxAttachmentBytes, cancellation) {
                    stillValid() && hasPermission(Manifest.permission.CAMERA)
                }
            } else rejected("Camera permission is unavailable")
            DeviceStage6Capability.MICROPHONE -> if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
                DeviceStage6SensorCapture.microphone(context, maxAttachmentBytes, cancellation) {
                    stillValid() && hasPermission(Manifest.permission.RECORD_AUDIO)
                }
            } else rejected("Microphone permission is unavailable")
        }
    }

    private fun selectedItem(
        request: DeviceStage6OperationRequest,
        maxAttachmentBytes: Int,
        stillValid: () -> Boolean,
        cancellation: DeviceStage6Cancellation,
        queries: DeviceStage6Queries,
    ): DeviceStage6Result {
        val uri = contentUri(request) ?: return rejected("A user-granted content URI is required")
        if (request.operation == DeviceStage6Operation.DELETE) return deleteDocument(request, uri, stillValid, queries)
        if (request.capability == DeviceStage6Capability.MEDIA && !isMediaUri(uri)) {
            return rejected("Target is not a media item")
        }
        return when (request.operation) {
            DeviceStage6Operation.READ -> readAttachment(uri, request.fields["selected_mime"], maxAttachmentBytes, stillValid, cancellation)
            DeviceStage6Operation.CREATE,
            DeviceStage6Operation.UPDATE -> rejected("File writes require a user-selected destination")
            else -> rejected("Unsupported file operation")
        }
    }

    private fun readAttachment(
        uri: Uri,
        expectedMime: String?,
        maxAttachmentBytes: Int,
        stillValid: () -> Boolean,
        cancellation: DeviceStage6Cancellation,
    ): DeviceStage6Result {
        if (!stillValid()) return expired()
        val signal = CancellationSignal()
        val release = cancellation.register { runCatching { signal.cancel() } }
        return try {
            val attachment = AiAttachmentReader.read(
                resolver, uri, cancellation = signal, maxBytes = maxAttachmentBytes, expectedMime = expectedMime, stillValid = stillValid,
            )
            if (!stillValid()) {
                attachment.bytes.fill(0)
                expired()
            } else DeviceStage6Result(DeviceStage6ResultStatus.SUCCESS, "Selected data is ready", attachment)
        } catch (_: java.util.concurrent.CancellationException) {
            expired()
        } catch (_: android.os.OperationCanceledException) {
            expired()
        } catch (_: Exception) {
            DeviceStage6Result(DeviceStage6ResultStatus.FAILED, "Selected data could not be read")
        } finally {
            release.close()
        }
    }

    private fun settings(request: DeviceStage6OperationRequest, stillValid: () -> Boolean): DeviceStage6Result {
        val key = request.fields["key"]?.takeIf { it in SAFE_SYSTEM_KEYS } ?: return rejected("System setting is not allowed")
        if (request.operation == DeviceStage6Operation.READ) {
            if (!stillValid()) return expired()
            val value = Settings.System.getString(resolver, key) ?: return success("Setting is unset")
            return success("Setting $key is set to ${value.take(MAX_SETTING_VALUE)}")
        }
        if (request.operation != DeviceStage6Operation.MODIFY || !Settings.System.canWrite(context)) {
            return rejected("System settings write access is unavailable")
        }
        val value = request.fields["value"]?.takeIf { it.length <= MAX_SETTING_VALUE }
            ?: return rejected("Setting value is invalid")
        if (!validSettingValue(key, value)) return rejected("Setting value is invalid")
        if (!stillValid()) return expired()
        return if (Settings.System.putString(resolver, key, value)) success("System setting changed")
        else failed("System setting was not changed")
    }

    private fun validSettingValue(key: String, value: String): Boolean =
        dev.zeroinput.ai.api.DeviceStage6ToolCatalog.validSettingValue(key, value)

    private fun notifications(request: DeviceStage6OperationRequest, stillValid: () -> Boolean): DeviceStage6Result {
        if (request.operation != DeviceStage6Operation.READ) return rejected("Notification actions are read-only")
        val packageName = request.target.packageName ?: return rejected("Notification package is required")
        if (!stillValid()) return expired()
        if (!hasNotificationAccess()) return rejected("Notification access is unavailable")
        val values = DeviceStage6NotificationStore.findForPackage(packageName)
        if (!stillValid()) return expired()
        if (values.isEmpty()) return failed("No current notifications were found for this package")
        return success(DeviceStage6NotificationSanitizer.summary(values))
    }

    private fun sms(request: DeviceStage6OperationRequest, stillValid: () -> Boolean, queries: DeviceStage6Queries): DeviceStage6Result {
        return when (request.operation) {
            DeviceStage6Operation.READ -> {
                if (!stillValid()) return expired()
                if (!hasPermission(Manifest.permission.READ_SMS)) return rejected("SMS read permission is unavailable")
                val address = request.target.id.takeIf(String::isNotBlank) ?: return rejected("SMS phone number is required")
                val result = queries.query(Telephony.Sms.Inbox.CONTENT_URI, SMS_PROJECTION,
                    "${Telephony.Sms.ADDRESS}=?", arrayOf(address),
                    "${Telephony.Sms.DATE} DESC, ${Telephony.Sms._ID} DESC")?.use { cursor ->
                    if (!cursor.moveToFirst()) return failed("SMS is unavailable")
                    success("SMS ${cursor.getString(1).orEmpty()}: ${cursor.getString(2).orEmpty()}"
                        .takeWholeCodePoints(DeviceStage6ResultLimit))
                } ?: failed("SMS is unavailable")
                if (!stillValid()) expired() else result
            }
            DeviceStage6Operation.SEND -> {
                if (!hasPermission(Manifest.permission.SEND_SMS)) return rejected("SMS send permission is unavailable")
                val address = request.target.id.takeIf(String::isNotBlank) ?: return rejected("SMS address is required")
                val body = request.fields["body"]?.takeIf(String::isNotBlank) ?: return rejected("SMS body is required")
                if (body.length > AiLimits.MAX_INPUT_CHARS) return rejected("SMS body is too long")
                if (!stillValid()) return expired()
                val smsManager = (if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
                    else @Suppress("DEPRECATION") SmsManager.getDefault())
                    ?: return unavailable("SMS service is unavailable")
                if (smsManager.divideMessage(body).singleOrNull() != body) {
                    return rejected("SMS body exceeds one message")
                }
                if (!stillValid()) return expired()
                smsManager.sendTextMessage(address, null, body, null, null)
                success("SMS send requested")
            }
            DeviceStage6Operation.DELETE -> rejected("SMS deletion is not enabled")
            else -> rejected("Unsupported SMS operation")
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun telephony(request: DeviceStage6OperationRequest, stillValid: () -> Boolean, queries: DeviceStage6Queries): DeviceStage6Result {
        return when (request.operation) {
        DeviceStage6Operation.READ -> {
            if (!stillValid()) return expired()
            if (!hasPermission(Manifest.permission.READ_CALL_LOG)) return rejected("Call log permission is unavailable")
            val number = request.target.id.takeIf(String::isNotBlank) ?: return rejected("Call phone number is required")
            val result = queries.query(CallLog.Calls.CONTENT_URI, CALL_PROJECTION,
                "${CallLog.Calls.NUMBER}=?", arrayOf(number), "${CallLog.Calls.DATE} DESC")?.use { cursor ->
                if (!cursor.moveToFirst()) failed("Call is unavailable")
                else success("Call ${cursor.getString(1).orEmpty()} ${cursor.getLong(2)}"
                    .takeWholeCodePoints(DeviceStage6ResultLimit))
            } ?: failed("Call is unavailable")
            if (!stillValid()) expired() else result
        }
        DeviceStage6Operation.SEND -> {
            if (!hasPermission(Manifest.permission.CALL_PHONE)) return rejected("Call permission is unavailable")
            val number = request.target.id.takeIf(String::isNotBlank) ?: return rejected("Call number is required")
            if (!stillValid()) return expired()
            val telecom = context.getSystemService(TelecomManager::class.java) ?: return unavailable("Telephony service unavailable")
            if (!stillValid()) return expired()
            return try {
                telecom.placeCall(Uri.fromParts("tel", number, null), null)
                success("Call request started")
            } catch (_: SecurityException) {
                rejected("Call permission is unavailable")
            }
        }
        else -> rejected("Unsupported phone operation")
        }
    }

    private fun contacts(request: DeviceStage6OperationRequest, stillValid: () -> Boolean, queries: DeviceStage6Queries): DeviceStage6Result {
        return when (request.operation) {
            DeviceStage6Operation.READ -> readContact(request, stillValid, queries)
            DeviceStage6Operation.CREATE -> createContact(request, stillValid)
            DeviceStage6Operation.UPDATE -> updateContact(request, stillValid, queries)
            DeviceStage6Operation.DELETE -> deleteContact(request, stillValid, queries)
            else -> rejected("Unsupported contact operation")
        }
    }

    private fun readContact(request: DeviceStage6OperationRequest, stillValid: () -> Boolean, queries: DeviceStage6Queries): DeviceStage6Result {
        val displayName = request.target.id.takeIf(DeviceStage6ToolCatalog::validRecordName) ?: return rejected("Contact name is required")
        if (!stillValid()) return expired()
        val contact = findContact(displayName, queries) ?: return failed("Contact is unavailable or ambiguous")
        val id = contact.first
        val name = contact.second
        val phones = readContactValues(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.CONTACT_ID, id, queries)
            ?: return if (stillValid()) failed("Contact details unavailable") else expired()
        val emails = readContactValues(ContactsContract.CommonDataKinds.Email.CONTENT_URI,
            ContactsContract.CommonDataKinds.Email.ADDRESS, ContactsContract.CommonDataKinds.Email.CONTACT_ID, id, queries)
            ?: return if (stillValid()) failed("Contact details unavailable") else expired()
        if (!stillValid()) return expired()
        return success((listOf("Contact $name") + phones.map { "Phone $it" } + emails.map { "Email $it" })
            .joinToString("; ").takeWholeCodePoints(DeviceStage6ResultLimit))
    }

    private fun readContactValues(uri: Uri, column: String, idColumn: String, id: Long, queries: DeviceStage6Queries): List<String>? {
        val values = mutableListOf<String>()
        queries.query(uri, arrayOf(column), "$idColumn=?", arrayOf(id.toString()), null)?.use { cursor ->
            while (cursor.moveToNext() && values.size < MAX_CONTACT_VALUES) {
                val value = cursor.getString(0)?.takeIf(String::isNotBlank) ?: continue
                values += if (value.length <= MAX_CONTACT_VALUE_CHARS) value
                    else value.takeWholeCodePoints(MAX_CONTACT_VALUE_CHARS - 1) + "…"
            }
        } ?: return null
        return values
    }

    private fun createContact(request: DeviceStage6OperationRequest, stillValid: () -> Boolean): DeviceStage6Result {
        val name = request.fields["display_name"]?.takeIf(DeviceStage6ToolCatalog::validRecordName) ?: return rejected("Contact name is required")
        if (!stillValid()) return expired()
        val operations = arrayListOf(
            android.content.ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI).build(),
            android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name).build(),
        )
        request.fields["phone"]?.takeIf(String::isNotBlank)?.let { phone ->
            operations += android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone).build()
        }
        request.fields["email"]?.takeIf(String::isNotBlank)?.let { email ->
            operations += android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email).build()
        }
        if (!stillValid()) return expired()
        resolver.applyBatch(ContactsContract.AUTHORITY, operations)
        return success("Contact created")
    }

    private fun updateContact(request: DeviceStage6OperationRequest, stillValid: () -> Boolean, queries: DeviceStage6Queries): DeviceStage6Result {
        val contactName = request.target.id.takeIf(DeviceStage6ToolCatalog::validRecordName) ?: return rejected("Contact name is required")
        val newName = request.fields["new_display_name"]?.takeIf(DeviceStage6ToolCatalog::validRecordName) ?: return rejected("New contact name is required")
        if (!stillValid()) return expired()
        val contact = findContact(contactName, queries) ?: return failed("Contact is unavailable or ambiguous")
        val rawContacts = findRawContacts(contact.first, queries)
        if (rawContacts.size > 1) return rejected("Contact has multiple raw contacts; change it in the contacts app")
        val rawId = rawContacts.singleOrNull() ?: return failed("Contact is unavailable")
        if (!stillValid()) return expired()
        val values = contactDisplayNameValues(newName)
        val selection = "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?"
        val args = arrayOf(rawId.toString(), ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
        if (!stillValid()) return expired()
        val changed = resolver.update(ContactsContract.Data.CONTENT_URI, values, selection, args)
        if (changed > 0) return success("Contact changed")
        if (!stillValid()) return expired()
        val inserted = resolver.insert(ContactsContract.Data.CONTENT_URI, contactDisplayNameValues(newName).apply {
            put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
            put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
        })
        return if (inserted != null) success("Contact changed") else failed("Contact was not changed")
    }

    private fun contactDisplayNameValues(name: String) = android.content.ContentValues().apply {
        put(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
        // Replace the full name; stale structured components must not rebuild the old display name.
        putNull(ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME)
        putNull(ContactsContract.CommonDataKinds.StructuredName.MIDDLE_NAME)
        putNull(ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME)
        putNull(ContactsContract.CommonDataKinds.StructuredName.PREFIX)
        putNull(ContactsContract.CommonDataKinds.StructuredName.SUFFIX)
        putNull(ContactsContract.CommonDataKinds.StructuredName.PHONETIC_GIVEN_NAME)
        putNull(ContactsContract.CommonDataKinds.StructuredName.PHONETIC_MIDDLE_NAME)
        putNull(ContactsContract.CommonDataKinds.StructuredName.PHONETIC_FAMILY_NAME)
    }

    private fun deleteContact(request: DeviceStage6OperationRequest, stillValid: () -> Boolean, queries: DeviceStage6Queries): DeviceStage6Result {
        val contactName = request.target.id.takeIf(DeviceStage6ToolCatalog::validRecordName) ?: return rejected("Contact name is required")
        if (!stillValid()) return expired()
        val contact = findContact(contactName, queries) ?: return failed("Contact is unavailable or ambiguous")
        val rawContacts = findRawContacts(contact.first, queries)
        if (rawContacts.size > 1) return rejected("Contact has multiple raw contacts; change it in the contacts app")
        val rawId = rawContacts.singleOrNull() ?: return failed("Contact is unavailable")
        if (!stillValid()) return expired()
        val deleted = resolver.delete(ContactsContract.RawContacts.CONTENT_URI,
            "${ContactsContract.RawContacts._ID}=?", arrayOf(rawId.toString()))
        return if (deleted == 1) success("Selected contact entry deleted") else failed("Contact was not deleted")
    }

    private fun findContact(displayName: String, queries: DeviceStage6Queries): Pair<Long, String>? {
        val matches = queries.query(ContactsContract.Contacts.CONTENT_URI, CONTACT_PROJECTION,
            "${ContactsContract.Contacts.DISPLAY_NAME}=?", arrayOf(displayName), null)?.use { cursor ->
            buildList { while (cursor.moveToNext() && size < 2) add(cursor.getLong(0) to cursor.getString(1)) }
        }.orEmpty()
        return matches.singleOrNull()
    }

    private fun findRawContacts(contactId: Long, queries: DeviceStage6Queries): List<Long> = queries.query(
        ContactsContract.RawContacts.CONTENT_URI,
        arrayOf(ContactsContract.RawContacts._ID),
        "${ContactsContract.RawContacts.CONTACT_ID}=?",
        arrayOf(contactId.toString()),
        "${ContactsContract.RawContacts._ID} ASC",
    )?.use { cursor ->
        buildList { while (size < 2 && cursor.moveToNext()) add(cursor.getLong(0)) }
    }.orEmpty()

    private fun calendar(request: DeviceStage6OperationRequest, stillValid: () -> Boolean, queries: DeviceStage6Queries): DeviceStage6Result {
        if (!DeviceStage6ToolCatalog.validRecordName(request.target.id)) return rejected("Invalid calendar target")
        val start = DeviceStage6ToolCatalog.epochMillis(request.fields["start_epoch_ms"])
            ?: return rejected("Invalid event start")
        return when (request.operation) {
            DeviceStage6Operation.READ -> {
                if (!stillValid()) return expired()
                val event = findCalendarEvent(request.target.id, start, queries)
                    ?: return failed("Calendar event is unavailable or ambiguous")
                val end = event.end?.takeIf { it > event.start }?.let { "to $it" } ?: "with unknown end time"
                val result = success("Calendar event ${event.title} from ${event.start} $end".takeWholeCodePoints(DeviceStage6ResultLimit))
                if (!stillValid()) expired() else result
            }
            DeviceStage6Operation.CREATE -> createCalendarEvent(request, stillValid, queries)
            DeviceStage6Operation.UPDATE -> {
                val event = findCalendarEvent(request.target.id, start, queries)
                    ?: return failed("Calendar event is unavailable or ambiguous")
                val values = calendarUpdateValues(request.fields) ?: return rejected("Calendar update fields are invalid")
                if (!stillValid()) return expired()
                val changed = resolver.update(CalendarContract.Events.CONTENT_URI, values,
                    "${CalendarContract.Events._ID}=?", arrayOf(event.id.toString()))
                if (changed == 1) success("Calendar event changed") else failed("Calendar event was not changed")
            }
            DeviceStage6Operation.DELETE -> {
                if (!stillValid()) return expired()
                val event = findCalendarEvent(request.target.id, start, queries)
                    ?: return failed("Calendar event is unavailable or ambiguous")
                if (!stillValid()) return expired()
                val removed = resolver.delete(CalendarContract.Events.CONTENT_URI,
                    "${CalendarContract.Events._ID}=?", arrayOf(event.id.toString()))
                if (removed == 1) success("Calendar event deleted") else failed("Calendar event was not deleted")
            }
            else -> rejected("Unsupported calendar operation")
        }
    }

    private fun createCalendarEvent(request: DeviceStage6OperationRequest, stillValid: () -> Boolean, queries: DeviceStage6Queries): DeviceStage6Result {
        val calendarName = request.target.id.takeIf(String::isNotBlank) ?: return rejected("Calendar name is required")
        val calendarId = findCalendarId(calendarName, queries) ?: return failed("Calendar is unavailable or ambiguous")
        val values = calendarValues(request.fields, requireTitle = true) ?: return rejected("Calendar event fields are invalid")
        values.put(CalendarContract.Events.CALENDAR_ID, calendarId)
        if (!stillValid()) return expired()
        val uri = resolver.insert(CalendarContract.Events.CONTENT_URI, values)
        return if (uri != null) success("Calendar event created") else failed("Calendar event was not created")
    }

    private fun findCalendarEvent(title: String, start: Long?, queries: DeviceStage6Queries): CalendarEventValue? {
        if (title.isBlank() || start == null || start <= 0L) return null
        val matches = queries.query(
            CalendarContract.Events.CONTENT_URI,
            CALENDAR_PROJECTION,
            "${CalendarContract.Events.TITLE}=? AND ${CalendarContract.Events.DTSTART}=?",
            arrayOf(title, start.toString()),
            null,
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext() && size < 2) {
                    add(CalendarEventValue(cursor.getLong(0), cursor.getString(1), cursor.getLong(2),
                        if (cursor.isNull(3)) null else cursor.getLong(3)))
                }
            }
        }.orEmpty()
        return matches.singleOrNull()
    }

    private fun findCalendarId(displayName: String, queries: DeviceStage6Queries): Long? {
        val matches = queries.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID),
            "${CalendarContract.Calendars.CALENDAR_DISPLAY_NAME}=? AND ${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL}>=?",
            arrayOf(displayName, CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
            null,
        )?.use { cursor -> buildList { while (cursor.moveToNext() && size < 2) add(cursor.getLong(0)) } }.orEmpty()
        return matches.singleOrNull()
    }

    private fun calendarValues(fields: Map<String, String>, requireTitle: Boolean): android.content.ContentValues? {
        val title = fields["title"]
        if (title != null && (!DeviceStage6ToolCatalog.validRecordName(title))) return null
        if (requireTitle && title == null) return null
        val start = fields["start_epoch_ms"]?.let { DeviceStage6ToolCatalog.epochMillis(it) ?: return null }
        val end = fields["end_epoch_ms"]?.let { DeviceStage6ToolCatalog.epochMillis(it) ?: return null }
        if (requireTitle && start == null) return null
        if ((start == null) != (end == null)) return null
        if (start != null && end != null && (end <= start || end - start > MAX_EVENT_DURATION_MS)) return null
        val description = fields["description"]
        if (description != null && (description.isBlank() || description.length > DeviceCalendarWrite.DESCRIPTION_LIMIT)) return null
        if (title == null && start == null && description == null) return null
        return android.content.ContentValues().apply {
            title?.let { put(CalendarContract.Events.TITLE, it) }
            if (start != null && end != null) {
                put(CalendarContract.Events.DTSTART, start)
                put(CalendarContract.Events.DTEND, end)
                put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id)
            }
            description?.let { put(CalendarContract.Events.DESCRIPTION, it) }
        }
    }

    private fun calendarUpdateValues(fields: Map<String, String>): android.content.ContentValues? {
        val updateFields = buildMap {
            fields["new_title"]?.let { put("title", it) }
            fields["new_start_epoch_ms"]?.let { put("start_epoch_ms", it) }
            fields["new_end_epoch_ms"]?.let { put("end_epoch_ms", it) }
            fields["description"]?.let { put("description", it) }
        }
        return calendarValues(updateFields, requireTitle = false)
    }

    private fun contentUri(request: DeviceStage6OperationRequest): Uri? {
        val target = request.target.id
        val selected = request.fields["selected_uri"]
        if (selected != null && selected != target) return null
        return target.toUri().takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
    }

    private fun deleteDocument(
        request: DeviceStage6OperationRequest,
        uri: Uri,
        stillValid: () -> Boolean,
        queries: DeviceStage6Queries,
    ): DeviceStage6Result {
        if (!stillValid()) return expired()
        val mime = request.fields["selected_mime"]
        if (request.fields["selected_uri"] != uri.toString() || DeviceAttachmentTypes.category(mime) != request.capability ||
            DocumentsContract.isTreeUri(uri) || !DocumentsContract.isDocumentUri(context, uri)) {
            return rejected("A selected document is required")
        }
        if (!canWrite(uri)) return rejected("Delete permission is unavailable")
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
        val supported = queries.query(uri, projection, null, null, null)?.use { cursor ->
            cursor.moveToFirst() &&
                cursor.getString(cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)) == DocumentsContract.getDocumentId(uri) &&
                cursor.getString(cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE))?.substringBefore(';')?.lowercase() == mime &&
                cursor.getInt(cursor.getColumnIndexOrThrow(Document.COLUMN_FLAGS)) and Document.FLAG_SUPPORTS_DELETE != 0 &&
                !cursor.moveToNext()
        } == true
        if (!stillValid()) return expired()
        if (!supported || !canWrite(uri)) return rejected("Document deletion is unavailable")
        if (!stillValid()) return expired()
        // There is no cancellation or safe fallback once the provider receives this one write.
        return try {
            val deleted = DocumentsContract.deleteDocument(resolver, uri)
            if (!stillValid()) expired() else if (deleted) success("Selected item deleted")
            else failed("Document deletion could not be confirmed")
        } catch (_: java.io.FileNotFoundException) {
            failed("Document deletion could not be confirmed")
        } catch (_: RuntimeException) {
            failed("Document deletion could not be confirmed")
        }
    }

    private fun canWrite(uri: Uri): Boolean = context.checkUriPermission(uri, Process.myPid(), Process.myUid(),
        Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED

    private fun isMediaUri(uri: Uri): Boolean = resolver.getType(uri)?.lowercase()?.let {
        it.startsWith("image/") || it.startsWith("audio/") || it.startsWith("video/")
    } == true

    private fun hasNotificationAccess(): Boolean = runCatching {
        android.provider.Settings.Secure.getString(resolver, "enabled_notification_listeners")
            ?.split(':')?.any { ComponentName.unflattenFromString(it)?.packageName == context.packageName } == true
    }.getOrDefault(false)

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun success(value: String) = DeviceStage6Result(DeviceStage6ResultStatus.SUCCESS, value)
    private fun expired() = DeviceStage6Result(DeviceStage6ResultStatus.EXPIRED, "Task grant expired")
    private fun failed(value: String) = DeviceStage6Result(DeviceStage6ResultStatus.FAILED, value)
    private fun rejected(value: String) = DeviceStage6Result(DeviceStage6ResultStatus.REJECTED, value)
    private fun unavailable(value: String) = DeviceStage6Result(DeviceStage6ResultStatus.UNAVAILABLE, value)

    private companion object {
        const val MAX_SETTING_VALUE = 128
        const val MAX_CONTACT_VALUES = 3
        const val MAX_CONTACT_VALUE_CHARS = 128
        const val MAX_EVENT_DURATION_MS = 24 * 60 * 60 * 1_000L
        const val DeviceStage6ResultLimit = 2_048
        val SAFE_SYSTEM_KEYS = setOf(
            Settings.System.SCREEN_BRIGHTNESS,
            Settings.System.SCREEN_OFF_TIMEOUT,
            Settings.System.ACCELEROMETER_ROTATION,
            Settings.System.SOUND_EFFECTS_ENABLED,
        )
        val SMS_PROJECTION = arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY)
        val CALL_PROJECTION = arrayOf(CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.DATE)
        val CONTACT_PROJECTION = arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME)
        val CALENDAR_PROJECTION = arrayOf(CalendarContract.Events._ID, CalendarContract.Events.TITLE,
            CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND)
    }

    private data class CalendarEventValue(val id: Long, val title: String, val start: Long, val end: Long?)
}
