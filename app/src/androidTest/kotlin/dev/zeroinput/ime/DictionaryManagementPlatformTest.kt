package dev.zeroinput.ime

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.dictionary.importer.RimeTextDictionaryParser
import dev.zeroinput.ime.personalization.DictionaryPersonalizationStore
import dev.zeroinput.languagepack.BuiltInDictionaryStore
import dev.zeroinput.languagepack.PublicDictionaryStore
import dev.zeroinput.security.EncryptedFileStore
import dev.zeroinput.userdata.DictionaryEdit
import dev.zeroinput.userdata.DictionaryEditRepository
import dev.zeroinput.userdata.DictionaryWord
import dev.zeroinput.userdata.UserLexiconRepository
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class DictionaryManagementPlatformTest {
    @Test fun cancellationAfterEncryptionPreservesTheCommittedFileAndDiscardsTheStagedEdit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "edit-cancel-").toFile()
        val isolated = object : ContextWrapper(context) { override fun getNoBackupFilesDir() = root }
        val alias = "zeroinput.test.dictionary-cancellation"
        fun open() = DictionaryEditRepository(EncryptedFileStore(isolated, "fixture.bin", alias))
        val edits = open()
        val file = File(root, "encrypted/fixture.bin")
        val staged = File(root, "encrypted/fixture.bin.new")
        try {
            edits.rename("fixture", "Original")
            val original = file.readBytes()
            var observed = false
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                edits.rename("fixture", "Cancelled", displayedName = "Original") {
                    observed = staged.isFile && staged.length() > 0
                    !observed
                }
            }
            assertTrue(observed)
            assertFalse(staged.exists())
            assertTrue(original.contentEquals(file.readBytes()))
            assertTrue(open().read().names["fixture"] == "Original")
            edits.rename("fixture", "Updated", displayedName = "Original")
            assertTrue(open().read().names["fixture"] == "Updated")
        } finally { edits.clear(); root.deleteRecursively() }
    }

    @Test fun oldSelectionCannotIncrementTheNewReadingOfAnEncryptedOverride() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "selection-").toFile()
        val isolated = object : ContextWrapper(context) { override fun getNoBackupFilesDir() = root }
        val edits = DictionaryEditRepository(EncryptedFileStore(isolated, "edit.bin", "zeroinput.test.selection-edits"))
        val disk = EncryptedFileStore(isolated, "terms.bin", "zeroinput.test.selection-terms")
        val store = DictionaryPersonalizationStore(UserLexiconRepository(disk), edits,
            { setOf("fixture") }, { ChineseInputOptions() })
        val original = DictionaryWord("原词", "yuan ci", 1)
        val word = DictionaryWord("重", "chong", 1)
        try {
            edits.save(DictionaryEdit("fixture", original, word))
            val old = store.suggestionsFor("chong", InputLanguage.CHINESE, 8).single()
            edits.save(DictionaryEdit("fixture", original, word.copy(reading = "zhong")),
                displayed = DictionaryEdit("fixture", original, word))
            store.recordUse(old.id, true)
            assertTrue(UserLexiconRepository(disk).list().isEmpty())
            val fresh = store.suggestionsFor("zhong", InputLanguage.CHINESE, 8).single()
            store.recordUse(fresh.id, true)
            val term = UserLexiconRepository(disk).list().single()
            assertTrue(term.shortcut == "zhong" && term.value == fresh.text && term.frequency == 1)
        } finally {
            try { edits.clear() } finally {
                try { disk.delete(deleteKey = true) } finally { root.deleteRecursively() }
            }
        }
    }

    @Test fun builtInDeletionKeepsBaseCharactersAndRestoresOfflineWhileDownloadsRetainEditsAndDisabledState() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "dictionary-management-test")
        check(!root.exists())
        val isolated = object : ContextWrapper(context) { override fun getNoBackupFilesDir() = root }
        val downloads = PublicDictionaryStore(isolated)
        val bundled = BuiltInDictionaryStore(isolated, downloads)
        val edits = DictionaryEditRepository(EncryptedFileStore(isolated, "fixture.bin", "zeroinput.test.dictionary-edits"))
        val word = DictionaryWord("公开测试", "gong kai ce shi", 42)
        fun install(id: String) = downloads.install(id, "Fixture", "WANXIANG", "fixture",
            "---\nname: fixture\n...\n公开测试\tgong kai ce shi\t1\n".byteInputStream(), RimeTextDictionaryParser())
        try {
            assertEquals(16, bundled.list().size)
            assertThrows(IllegalArgumentException::class.java) { bundled.remove("zi") }
            assertThrows(IllegalArgumentException::class.java) { bundled.setEnabled("zi", false) }
            bundled.remove("jichu")
            bundled.withSnapshot { assertTrue("jichu" in it.disabledBuiltInTables); assertFalse("zi" in it.disabledBuiltInTables) }
            bundled.restore("jichu")
            assertTrue(bundled.list().single { it.table == "jichu" }.enabled)
            install("fixture")
            downloads.setEnabled("fixture", false)
            edits.save(DictionaryEdit("fixture", null, word))
            install("fixture")
            assertFalse(downloads.list().single().enabled)
            assertEquals(word, edits.read().entries.single().replacement)
            install("builtin_jichu")
            bundled.withSnapshot { assertEquals(setOf("jichu"), it.builtInReplacements.keys); assertTrue(it.extraFiles.isEmpty()) }
            bundled.remove("jichu")
            assertFalse(downloads.list().any { it.id == "builtin_jichu" })
        } finally { edits.clear(); root.deleteRecursively() }
    }

    @Test fun encryptedEditsRejectTamperingAndLostKeysWithoutRewritingData() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "dictionary-encryption-test")
        check(!root.exists())
        val isolated = object : ContextWrapper(context) { override fun getNoBackupFilesDir() = root }
        val alias = "zeroinput.test.dictionary-integrity"
        val edits = DictionaryEditRepository(EncryptedFileStore(isolated, "fixture.bin", alias))
        try {
            edits.save(DictionaryEdit("fixture", null, DictionaryWord("公开测试", "gong kai ce shi", 1)))
            val file = File(root, "encrypted/fixture.bin")
            val original = file.readBytes()
            assertFalse(String(original, Charsets.UTF_8).contains("公开测试"))
            file.writeBytes(original.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() })
            assertThrows(Exception::class.java) { edits.read() }
            file.writeBytes(original)
            java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            assertThrows(Exception::class.java) { edits.read() }
        } finally { edits.clear(); root.deleteRecursively() }
    }
}
