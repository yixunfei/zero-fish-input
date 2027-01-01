package dev.zeroinput.ime

import android.app.Application
import android.content.ContextWrapper
import dev.zeroinput.ime.management.ImportDocument
import dev.zeroinput.ime.management.installDocument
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LanguagePackImportTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun storageContext() = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getNoBackupFilesDir(): File = temporary.root.resolve("storage")
        override fun getCacheDir(): File = temporary.root.resolve("cache")
    }

    @Test fun malformedLanguageTagsCannotReplaceAWorkingPack() {
        val installer = LanguagePackInstaller(storageContext())
        for (valid in listOf("en-US", "zh-Hans")) {
            val before = installer.install(archive("ok", tag = valid).inputStream())
            assertEquals(valid, before.manifest.languageTag)
            for (bad in listOf("en-a", "zh-x", "en-US-GB", "zh-Hans-CN-CN", "en-US ")) {
                assertThrows(IllegalArgumentException::class.java) {
                    installer.install(archive("bad", tag = bad).inputStream())
                }
                assertEquals(listOf(before), installer.listInstalled())
            }
        }
    }

    @Test fun committedDisableAndRemovalSurviveAnInterruptedRegistryRefresh() {
        val installer = LanguagePackInstaller(storageContext())
        val pack = installer.install(archive("你").inputStream())
        LanguagePackRegistry(installer).use { registry ->
            registry.refresh()
            val revision = registry.revision(pack.key)
            assertTrue(revision > 0)
            fun assertRevoked() {
                assertNull(registry.create(pack.key))
                countInterruptChecks(cancelAt = 1) {
                    assertThrows(CancellationException::class.java) { registry.refresh() }
                }
                assertFalse(registry.contains(pack.key))
                assertFalse(registry.supports(pack.key, InputLanguage.CHINESE))
                assertTrue(registry.descriptors().isEmpty())
                assertNull(registry.create(pack.key))
            }
            assertTrue(installer.setEnabled(pack, false))
            assertRevoked()
            assertTrue(installer.setEnabled(pack, true))
            assertFalse(registry.contains(pack.key))
            registry.refresh()
            assertTrue(registry.revision(pack.key) > revision)
            assertTrue(installer.remove(pack))
            assertRevoked()
            assertTrue(registry.refresh().isEmpty())
        }
    }

    @Test fun committedReplacementStaysPendingAfterAnInterruptedRefreshAndIndependentListRead() {
        val installer = LanguagePackInstaller(storageContext())
        val original = installer.install(archive("你").inputStream())
        LanguagePackRegistry(installer).use { registry ->
            registry.refresh()
            assertFalse(registry.refreshPending)
            val before = registry.revision(original.key)
            assertThrows(IllegalArgumentException::class.java) {
                installer.install(archive("误", code = "9").inputStream())
            }
            assertFalse(registry.refreshPending)
            val updated = installer.install(archive("妮").inputStream())
            assertTrue(registry.refreshPending)
            countInterruptChecks(cancelAt = 1) {
                assertThrows(CancellationException::class.java) { registry.refresh() }
            }
            assertEquals(listOf(updated), installer.listInstalled())
            assertTrue(registry.refreshPending)
            assertEquals(before, registry.revision(original.key))
            assertEquals(listOf(updated), registry.refresh())
            assertFalse(registry.refreshPending)
            assertTrue(registry.revision(updated.key) > before)
        }
    }

    @Test fun closingDuringTheLastScanCheckpointPreventsLatePublication() {
        val installer = LanguagePackInstaller(storageContext())
        val pack = archive("你").inputStream().use(installer::install)
        val registry = LanguagePackRegistry(installer)
        val checkpoints = countInterruptChecks { registry.refresh() }
        assertTrue(registry.contains(pack.key))
        countInterruptChecks(cancelAt = checkpoints, interruptAtCheckpoint = false, beforeCancel = {
            val close = FutureTask { registry.close() }
            Thread(close).start()
            close.get(5, TimeUnit.SECONDS)
            assertFalse(registry.contains(pack.key))
        }) { registry.refresh() }
        assertTrue(registry.descriptors().isEmpty())
        assertNull(registry.create(pack.key))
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
    private fun countInterruptChecks(cancelAt: Int = -1, interruptAtCheckpoint: Boolean = true, beforeCancel: () -> Unit = {}, block: () -> Unit): Int {
        var checks = 0
        val task = FutureTask { block(); checks }
        val worker = object : Thread(task) {
            override fun isInterrupted(): Boolean {
                if (currentThread() === this && ++checks == cancelAt) {
                    beforeCancel()
                    if (interruptAtCheckpoint) interrupt()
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
        var closes = 0
        fun source() = ImportDocument(open = {
            object : ByteArrayInputStream(replacement) {
                override fun close() {
                    super.close()
                    if (++closes == 1) throw IOException("Fixture close failure")
                }
            }
        })

        assertThrows(IOException::class.java) { installer.installDocument(source()) { true } }
        assertEquals(1, closes)
        assertTrue(installer.installedSnapshot() == listOf(original))
        assertTrue(installer.listInstalled() == listOf(original))
        assertTrue(context.cacheDir.resolve("language-pack-import").listFiles().orEmpty().isEmpty())

        val installed = installer.installDocument(source()) { true }
        assertEquals(2, closes)
        assertEquals(original.key, installed.key)
        assertTrue(installed.manifest != original.manifest)
        assertTrue(installer.listInstalled() == listOf(installed))
    }

    @Test fun stalledArchiveCopyDoesNotBlockAnotherImportOrReplaceItAfterCancellation() {
        val installer = LanguagePackInstaller(storageContext())
        val opened = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val active = java.util.concurrent.atomic.AtomicBoolean(true)
        val stale = FutureTask {
            installer.installDocument(ImportDocument(open = {
                object : ByteArrayInputStream(archive("first")) {
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        opened.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                        return super.read(buffer, offset, length)
                    }
                }
            }), active::get)
        }
        Thread(stale).start()
        try {
            assertTrue(opened.await(3, TimeUnit.SECONDS))
            val next = FutureTask { installer.install(archive("second").inputStream()) }
            Thread(next).start()
            val installed = next.get(3, TimeUnit.SECONDS)
            active.set(false)
            release.countDown()
            val failure = assertThrows(java.util.concurrent.ExecutionException::class.java) {
                stale.get(3, TimeUnit.SECONDS)
            }
            assertTrue(failure.cause is CancellationException)
            assertEquals(listOf(installed), installer.listInstalled())
        } finally {
            active.set(false)
            release.countDown()
        }
    }

    @Test fun revocationDuringExtractionStopsBeforeWritingTheWholeDictionary() {
        val data = "word\nni\t".repeat(12_000) + "word"
        val replacement = archive(data)
        assertCancelledReplacement(replacement) { staged ->
            staged.resolve("dictionary.txt").length() in 1L until data.length.toLong()
        }
    }

    @Test fun revocationWhileReadingTheStagedDictionaryTakesPriorityOverInvalidCodes() {
        val invalid = archive("word\n9\t".repeat(12_000) + "word", code = "9")
        var checks = 0
        assertCancelledReplacement(invalid) { staged ->
            // The manifest is written only after extraction. Allow the probe to start reading.
            staged.resolve("manifest.json").isFile && ++checks >= 5
        }
    }

    private fun assertCancelledReplacement(replacement: ByteArray, cancel: (File) -> Boolean) {
        val context = storageContext()
        val installer = LanguagePackInstaller(context)
        val original = installer.install(archive("original").inputStream())
        val staging = context.noBackupFilesDir.resolve("language-packs/.staging")
        var revoked = false
        assertThrows(CancellationException::class.java) {
            installer.installFromDocument(current = {
                if (staging.listFiles().orEmpty().any(cancel)) revoked = true
                !revoked
            }) { copy -> replacement.inputStream().use(copy) }
        }
        assertTrue(revoked)
        assertTrue(staging.listFiles().orEmpty().isEmpty())
        assertTrue(context.cacheDir.resolve("language-pack-import").listFiles().orEmpty().isEmpty())
        assertEquals(listOf(original), installer.installedSnapshot())
        assertEquals(listOf(original), installer.listInstalled())
    }

    @Test fun singleUnreachableCodeCannotActivateOrReplaceAnInstalledPack() {
        val installer = LanguagePackInstaller(storageContext())
        for (tag in listOf("zh", "en")) {
            for (code in listOf("9", "9b", "-b", "_b", "'b")) {
                val invalid = archive("丁", code, tag)
                assertThrows(IllegalArgumentException::class.java) { invalid.inputStream().use(installer::install) }
                assertTrue(installer.listInstalled().isEmpty())
                val original = archive("甲", "a9b", tag).inputStream().use(installer::install)
                assertThrows(IllegalArgumentException::class.java) { invalid.inputStream().use(installer::install) }
                assertEquals(listOf(original), installer.installedSnapshot())
                assertEquals(listOf(original), installer.listInstalled())
                assertTrue(installer.remove(original))
            }
        }
    }

    @Test fun invalidCodesCannotReplaceAPackBySwappingColumnsOrUsingUnicodeDigits() {
        val installer = LanguagePackInstaller(storageContext())
        for (tag in listOf("zh", "en")) {
            val original = archive("old", "ni", tag).inputStream().use(installer::install)
            for (code in listOf("9.b", "+b", "9".repeat(65), "a９b", "a١b", "a१b")) {
                assertThrows(IllegalArgumentException::class.java) {
                    archive("word", code, tag).inputStream().use(installer::install)
                }
                assertEquals(listOf(original), installer.installedSnapshot())
                assertEquals(listOf(original), installer.listInstalled())
            }
            assertTrue(installer.remove(original))
        }
    }

    @Test fun anExistingPackWithOnlyUnreachableCodesCannotBeEnabledAgain() {
        for (code in listOf("9", "9.b", "a９b", "a١b")) verifyUnavailablePack(code)
    }

    private fun verifyUnavailablePack(code: String) {
        val context = storageContext()
        val installer = LanguagePackInstaller(context)
        val pack = archive("甲").inputStream().use(installer::install)
        // Model a previously accepted installation with intact file sizes and hashes.
        java.util.zip.ZipInputStream(archive("word", code).inputStream()).use { zip ->
            for (name in listOf("manifest.json", "dictionary.txt")) {
                assertEquals(name, zip.nextEntry.name)
                pack.directory.resolve(name).writeBytes(zip.readBytes())
            }
        }
        val restarted = LanguagePackInstaller(context)
        LanguagePackRegistry(restarted).use { registry ->
            val existing = registry.refresh().single()
            assertTrue(existing.enabled)
            assertFalse(registry.contains(existing.key))
            assertTrue(registry.available().isEmpty())
            assertTrue(restarted.setEnabled(existing, false))
        }
        val disabled = restarted.listInstalled().single()
        assertFalse(disabled.enabled)
        assertFalse(restarted.setEnabled(disabled, true))
        assertFalse(restarted.setEnabled(disabled.manifest.id, disabled.manifest.version, true))
        assertTrue(restarted.enabled().isEmpty())
        assertTrue(restarted.remove(disabled))
    }

    private fun archive(value: String, code: String = "ni", tag: String = "zh"): ByteArray {
        val data = "$code\t$value\n".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val document = """
            {"formatVersion":1,"id":"fixture","version":"1","languageTag":"$tag","engineId":"fixture",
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
