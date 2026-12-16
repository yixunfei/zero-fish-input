package dev.zeroinput.ime

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.dictionary.importer.RimeTextDictionaryParser
import dev.zeroinput.languagepack.BuiltInDictionaryStore
import dev.zeroinput.languagepack.PublicDictionaryStore
import dev.zeroinput.languagepack.PublicResourceStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class PublicRegistryPlatformTest {
    @Test fun malformedListCannotAuthorizeCollectingPreviouslyInstalledDictionaries() = fixture { context ->
        val store = PublicDictionaryStore(context)
        val original = store.install("fixture", "Fixture", "ICE", "1",
            "---\nname: fixture\n...\n测试\tce shi\t1\n".byteInputStream(), RimeTextDictionaryParser())
        val registry = File(context.noBackupFilesDir, "public-dictionaries/installed.json")
        val blob = File(store.enabledFiles().single().path)
        val bytes = blob.readBytes()
        val valid = registry.readText()
        var publications = 0
        store.onPublished = { publications++ }
        for (damaged in listOf("[]$valid", valid.replace("\"enabled\":true", "\"enabled\":\"true\""),
            valid.replace("\"entries\":1", "\"entries\":1.5"))) {
            assertNotEquals(valid, damaged)
            registry.writeText(damaged)
            assertThrows(IllegalArgumentException::class.java) { store.remove("other") }
            assertEquals(damaged, registry.readText())
            assertArrayEquals(bytes, blob.readBytes())
            assertEquals(0, publications)
        }
        registry.writeText(valid)
        assertEquals(listOf(original), store.list())
        assertEquals(blob.path, store.enabledFiles().single().path)
    }

    @Test fun incompleteSelectionCannotRestoreDisabledTablesOrOverwriteEarlierChoices() = fixture { context ->
        val store = BuiltInDictionaryStore(context, PublicDictionaryStore(context))
        store.setEnabled("jichu", false)
        val registry = File(context.noBackupFilesDir, "builtin-dictionaries/selection.json")
        val valid = registry.readText()
        registry.writeText("{}$valid")
        assertThrows(IllegalArgumentException::class.java) { store.setEnabled("jichu", true) }
        assertEquals("{}$valid", registry.readText())
        registry.writeText(valid)
        assertFalse(store.list().single { it.table == "jichu" }.enabled)
    }

    @Test fun failedOfflineRestoreLeavesTheDownloadedReplacementUsableForRetry() = fixture { context ->
        val downloads = PublicDictionaryStore(context)
        val store = BuiltInDictionaryStore(context, downloads)
        val replacement = downloads.install("builtin_jichu", "Fixture", "WANXIANG", "1",
            "---\nname: fixture\n...\n测试\tce shi\t1\n".byteInputStream(), RimeTextDictionaryParser())
        store.setEnabled("jichu", false)
        val registry = File(context.noBackupFilesDir, "builtin-dictionaries/selection.json")
        val valid = registry.readText()
        registry.writeText("{")
        assertThrows(IllegalArgumentException::class.java) { store.restore("jichu") }
        assertThrows(IllegalArgumentException::class.java) { store.restoreAll(disableExtras = true) }
        assertTrue(downloads.list() == listOf(replacement))
        assertEquals(replacement.sha256, downloads.enabledFiles().single().sha256)
        registry.writeText(valid)
        store.restore("jichu")
        assertTrue(store.list().single { it.table == "jichu" }.enabled)
        assertTrue(downloads.list().isEmpty())
    }

    @Test fun failedSelectionWriteKeepsTheReplacementUntilOfflineRestoreSucceeds() = fixture { context ->
        val downloads = PublicDictionaryStore(context)
        val store = BuiltInDictionaryStore(context, downloads)
        val replacement = downloads.installFixture("builtin_jichu")
        store.setEnabled("jichu", false)
        val blob = File(downloads.enabledFiles().single().path)
        withReadOnlyDirectory(File(context.noBackupFilesDir, "builtin-dictionaries")) {
            assertThrows(IOException::class.java) { store.restore("jichu") }
        }
        assertTrue(downloads.list() == listOf(replacement))
        assertTrue(blob.isFile)
        assertFalse(store.list().single { it.table == "jichu" }.enabled)
        store.restore("jichu")
        assertTrue(store.list().single { it.table == "jichu" }.enabled)
        assertFalse(blob.exists())
    }

    @Test fun restoringDefaultsDoesNotPublishPartialChangesWhenEitherDirectoryIsReadOnly() = fixture { context ->
        val downloads = PublicDictionaryStore(context)
        val store = BuiltInDictionaryStore(context, downloads)
        val original = listOf("builtin_zi", "builtin_jichu", "extra").map { downloads.installFixture(it) }
        store.setEnabled("jichu", false)
        val files = downloads.enabledFiles()
        var publications = 0
        downloads.onPublished = { publications++ }
        store.onPublished = { publications++ }
        for (directory in listOf("public-dictionaries", "builtin-dictionaries")) {
            withReadOnlyDirectory(File(context.noBackupFilesDir, directory)) {
                assertThrows(IOException::class.java) { store.restoreAll(disableExtras = true) }
            }
            assertEquals(0, publications)
            assertTrue(downloads.list() == original)
            assertTrue(downloads.enabledFiles() == files)
            assertFalse(store.list().single { it.table == "jichu" }.enabled)
        }
    }

    @Test fun restoringDefaultsPublishesOneCompleteDownloadListAndRetainsExtraFiles() = fixture { context ->
        val downloads = PublicDictionaryStore(context)
        val store = BuiltInDictionaryStore(context, downloads)
        downloads.installFixture("builtin_zi")
        downloads.installFixture("builtin_jichu")
        val extra = downloads.installFixture("extra")
        store.setEnabled("jichu", false)
        val files = downloads.enabledFiles()
        var publications = 0
        downloads.onPublished = {
            publications++
            assertTrue(downloads.list() == listOf(extra.copy(enabled = false)))
            assertTrue(store.list().all { it.enabled && it.replacement == null })
        }
        store.restoreAll(disableExtras = true)
        assertEquals(1, publications)
        assertTrue(downloads.enabledFiles().isEmpty())
        assertTrue(files.filterNot { it.id == extra.id }.none { File(it.path).exists() })
        downloads.onPublished = {}
        downloads.setEnabled(extra.id, true)
        assertEquals(extra.sha256, downloads.enabledFiles().single().sha256)
    }

    private fun PublicDictionaryStore.installFixture(id: String) = install(id, "Fixture", "WANXIANG", "1",
        "---\nname: fixture\n...\n测试\tce shi\t1\n".byteInputStream(), RimeTextDictionaryParser())

    private fun withReadOnlyDirectory(directory: File, test: () -> Unit) {
        check(directory.setWritable(false, false))
        try { test() } finally { check(directory.setWritable(true, true)) }
    }

    @Test fun unreadableResourceRegistryCannotReenableDefaultsOrPublishChanges() = fixture { context ->
        val store = PublicResourceStore(context)
        val registry = File(context.noBackupFilesDir, "public-resources/registry.json")
        assertTrue(store.list().all { it.enabled })
        assertTrue(registry.mkdirs())
        assertTrue(store.list().none { it.enabled })
        assertThrows(IOException::class.java) { store.setEnabled("wanxiang-lts", true) }
        assertEquals(0L, store.revision)
        assertTrue(registry.isDirectory)
    }

    @Test fun invalidBackupCannotReplaceTheCommittedSelectionAndValidBackupStillRecovers() = fixture { context ->
        val store = PublicResourceStore(context)
        store.setEnabled("mini-int8", false)
        val registry = File(context.noBackupFilesDir, "public-resources/registry.json")
        val saved = registry.readBytes()
        val backup = File(registry.path + ".bak")
        assertTrue(backup.mkdir())
        assertTrue(store.list().none { it.enabled })
        assertArrayEquals(saved, registry.readBytes())
        assertTrue(backup.delete())
        assertTrue(registry.renameTo(backup))
        val recovered = store.list()
        assertFalse(recovered.single { it.pack.id == "mini-int8" }.enabled)
        assertTrue(recovered.single { it.pack.id == "wanxiang-lts" }.enabled)
        assertArrayEquals(saved, registry.readBytes())
    }

    private fun fixture(test: (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "registry-test-").toFile()
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext() = this
            override fun getNoBackupFilesDir() = root
        }
        try { test(context) } finally { check(root.deleteRecursively()) }
    }
}
