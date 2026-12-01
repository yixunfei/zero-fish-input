package dev.zeroinput.ime.ai.workflow

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import dev.zeroinput.ime.ai.AiDocumentTextReader
import dev.zeroinput.ime.ai.AiNewDocumentWriter
import java.security.MessageDigest

internal class WorkflowDocument(val uri: Uri, val title: String, val authority: String, val documentId: String) {
    val key = authority + "/" + documentId
}

internal object WorkflowDocuments {
    fun identify(context: Context, uri: Uri, effect: WorkflowEffect, operation: WorkflowOperation): WorkflowDocument {
        check(operation.current())
        val authority = requireNotNull(uri.authority)
        require(uri.scheme == ContentResolver.SCHEME_CONTENT && authority.length in 1..128 &&
            authority.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-" } &&
            uri.query == null && uri.fragment == null && !DocumentsContract.isTreeUri(uri) &&
            DocumentsContract.isDocumentUri(context, uri))
        val id = DocumentsContract.getDocumentId(uri)
        require(id.length in 1..512 && id.none(Char::isISOControl))
        val mode = if (effect == WorkflowEffect.READ) Intent.FLAG_GRANT_READ_URI_PERMISSION else Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        require(context.checkUriPermission(uri, Process.myPid(), Process.myUid(), mode) == PackageManager.PERMISSION_GRANTED)
        check(operation.current())
        if (effect == WorkflowEffect.WRITE) requireJsonDestination(context.contentResolver, uri)
        val title = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
            operation.signal)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }?.takeIf { it.isNotBlank() && it.length <= 160 && it.none { ch -> ch.isISOControl() || ch in '\u202a'..'\u202e' || ch in '\u2066'..'\u2069' } }
            .orEmpty()
        return WorkflowDocument(uri, title, authority, id)
    }

    fun read(resolver: ContentResolver, document: WorkflowDocument, operation: WorkflowOperation): String =
        AiDocumentTextReader.readCsv(resolver, document.uri, operation.signal, operation::current)

    fun write(resolver: ContentResolver, document: WorkflowDocument, payload: String, digest: String,
        operation: WorkflowOperation): AiNewDocumentWriter.Result {
        val bytes = payload.toByteArray(Charsets.UTF_8)
        return try {
            require(bytes.size in 1..32_768 && digest(bytes) == digest)
            check(operation.current())
            requireJsonDestination(resolver, document.uri)
            AiNewDocumentWriter.write(resolver, document.uri, bytes, operation.signal, operation::current, operation::beginWrite)
        } finally {
            bytes.fill(0)
        }
    }

    private fun requireJsonDestination(resolver: ContentResolver, uri: Uri) {
        require(resolver.getType(uri)?.substringBefore(';')?.trim().equals("application/json", ignoreCase = true))
    }

    fun digest(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        return try { digest(bytes) } finally { bytes.fill(0) }
    }

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
