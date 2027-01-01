package dev.zeroinput.ime.ai

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import dev.zeroinput.ime.ai.AiDocumentTextReader.InvalidText
import dev.zeroinput.ime.ai.AiDocumentTextReader.Problem
import java.io.File
import java.io.FileNotFoundException
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AiDocumentTextReaderTest {
    @get:Rule val directory = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val uri = Uri.parse("content://public.workflow/fixture")
    private lateinit var file: File
    private var opens = 0

    @Before fun registerDocument() {
        file = directory.newFile()
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "text/csv"
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                check(mode == "r")
                opens++
                if (!file.exists()) throw FileNotFoundException()
                return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Unexpected write")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        }
        val info = ProviderInfo().apply { authority = uri.authority }
        provider.attachInfo(app, info)
        ShadowContentResolver.registerProviderInternal(checkNotNull(uri.authority), provider)
    }

    private fun read(signal: CancellationSignal = CancellationSignal()) =
        AiDocumentTextReader.readCsv(app.contentResolver, uri, signal) { true }

    @Test fun emptyOversizedAndInvalidTextAreDistinctFromAccessFailure() {
        val cases = listOf(ByteArray(0) to Problem.EMPTY, ByteArray(32_769) to Problem.TOO_LARGE,
            byteArrayOf(0xc0.toByte()) to Problem.ENCODING, byteArrayOf(0) to Problem.ENCODING)
        for ((bytes, expected) in cases) {
            file.writeBytes(bytes)
            val error = assertThrows(InvalidText::class.java) { read() }
            assertEquals(expected, error.problem)
            assertNull(error.message)
        }
        file.writeBytes(ByteArray(32_768) { 65 })
        assertEquals(32_768, read().length)
        assertTrue(file.delete())
        assertThrows(FileNotFoundException::class.java) { read() }
        assertEquals(cases.size + 2, opens)
    }

    @Test fun cancelledReadNeverOpensTheDocument() {
        assertThrows(OperationCanceledException::class.java) { read(CancellationSignal().apply { cancel() }) }
        assertEquals(0, opens)
    }
}
