package dev.zeroinput.ime

import android.app.Application
import android.content.ContextWrapper
import android.net.Uri
import dev.zeroinput.languagepack.LanguagePackInstaller
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LanguagePackImportTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun failedDocumentCloseLeavesTheOriginalPackInPlaceAndAllowsRetry() {
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getNoBackupFilesDir(): File = temporary.root.resolve("storage")
            override fun getCacheDir(): File = temporary.root.resolve("cache")
        }
        val installer = LanguagePackInstaller(context)
        val original = archive("你").inputStream().use(installer::install)
        val replacement = archive("妮")
        val uri = Uri.parse("content://fixture/pack")
        var closes = 0
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            object : ByteArrayInputStream(replacement) {
                override fun close() {
                    super.close()
                    if (++closes == 1) throw IOException("Fixture close failure")
                }
            }
        }

        assertThrows(IOException::class.java) { installer.install(uri) }
        assertEquals(1, closes)
        assertTrue(installer.installedSnapshot() == listOf(original))
        assertTrue(installer.listInstalled() == listOf(original))
        assertTrue(context.cacheDir.resolve("language-pack-import").listFiles().orEmpty().isEmpty())

        val installed = installer.install(uri)
        assertEquals(2, closes)
        assertEquals(original.key, installed.key)
        assertTrue(installed.manifest != original.manifest)
        assertTrue(installer.listInstalled() == listOf(installed))
    }

    private fun archive(value: String): ByteArray {
        val data = "ni\t$value\n".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val document = """
            {"formatVersion":1,"id":"fixture","version":"1","languageTag":"zh","engineId":"fixture",
             "displayName":"Fixture","files":[{"path":"dictionary.txt","size":${data.size},"sha256":"$hash"}]}
        """.trimIndent()
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(document.toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("dictionary.txt"))
            zip.write(data)
            zip.closeEntry()
        }
        return bytes.toByteArray()
    }
}
