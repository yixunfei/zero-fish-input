package dev.zeroinput.ime

import android.app.Application
import android.content.ContextWrapper
import android.net.Uri
import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.languagepack.LanguagePackInstaller
import dev.zeroinput.languagepack.LanguagePackRegistry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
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

    private fun storageContext() = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getNoBackupFilesDir(): File = temporary.root.resolve("storage")
        override fun getCacheDir(): File = temporary.root.resolve("cache")
    }

    @Test fun cancellationAtPublicationKeepsThePreviousListAndEngineUntilRetry() {
        val context = storageContext()
        val installer = LanguagePackInstaller(context)
        val original = archive("你").inputStream().use(installer::install)
        LanguagePackRegistry(installer).use { registry ->
            registry.refresh()
            val revision = registry.revision(original.key)
            fun candidate() = checkNotNull(registry.create(original.key)).use { engine ->
                engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                engine.handle(EngineKey.Character("n"))
                engine.handle(EngineKey.Character("i")).snapshot.candidates.single().text
            }
            // Simulate a change on disk without updating this installer's in-memory snapshot.
            val other = LanguagePackInstaller(context)
            val replacement = archive("妮").inputStream().use(other::install)
            val checkpoints = LanguagePackRegistry(other).use { fresh ->
                countInterruptChecks { fresh.refresh() }
            }
            assertTrue(checkpoints > 0)
            countInterruptChecks(cancelAt = checkpoints, beforeCancel = {
                // The settings thread must not wait for dictionary loading or see the staged list.
                val snapshot = FutureTask { installer.installedSnapshot() }
                Thread(snapshot).start()
                assertEquals(listOf(original), snapshot.get(5, TimeUnit.SECONDS))
                assertEquals(revision, registry.revision(original.key))
            }) {
                assertThrows(CancellationException::class.java) { registry.refresh() }
            }
            assertEquals(revision, registry.revision(original.key))
            assertEquals("你", candidate())
            assertEquals(listOf(original), installer.installedSnapshot())
            assertEquals(listOf(replacement), registry.refresh())
            assertEquals(listOf(replacement), installer.installedSnapshot())
            assertTrue(registry.revision(original.key) > revision)
            assertEquals("妮", candidate())
        }
    }

    // Replay the same disk scan and interrupt its final checkpoint without racing a timer.
    private fun countInterruptChecks(cancelAt: Int = -1, beforeCancel: () -> Unit = {}, block: () -> Unit): Int {
        var checks = 0
        val task = FutureTask { block(); checks }
        val worker = object : Thread(task) {
            override fun isInterrupted(): Boolean {
                if (currentThread() === this && ++checks == cancelAt) {
                    beforeCancel()
                    interrupt()
                }
                return super.isInterrupted()
            }
        }
        worker.start()
        return task.get(10, TimeUnit.SECONDS)
    }

    @Test fun failedDocumentCloseLeavesTheOriginalPackInPlaceAndAllowsRetry() {
        val context = storageContext()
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
