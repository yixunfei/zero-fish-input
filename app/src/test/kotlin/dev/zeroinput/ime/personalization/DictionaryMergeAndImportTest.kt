package dev.zeroinput.ime.personalization

import dev.zeroinput.ime.download.GitHubRoute
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.core.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.*
import org.junit.Assert.*
import org.junit.Test

import dev.zeroinput.languagepack.*
import dev.zeroinput.ime.dictionaries.*
import dev.zeroinput.engine.rime.DictionaryEditReading
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
import org.json.JSONArray

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28])
class DictionaryMergeAndImportTest {
    @get:org.junit.Rule val directory = org.junit.rules.TemporaryFolder()
    private val context get() = org.robolectric.RuntimeEnvironment.getApplication()
    private var downloads = 0
    private val transport = object : DictionaryFileDownload {
        override fun download(address: String, target: File, limit: Long, timeoutMillis: Long, route: GitHubRoute, progress: (Long, Long) -> Unit) {
            downloads++
            target.writeText("---\nname: test\nversion: '1'\n...\n汉\than\t10\n")
        }
    }
    private val catalog get() = DictionaryCatalog(context.cacheDir, transport)
    private fun tree(vararg paths: String): List<CatalogItem> {
        val tree = JSONArray()
        for (path in paths) tree.put(JSONObject().put("path", "dicts/$path.dict.yaml").put("type", "blob").put("size", 40))
        return catalog.parseGithubTree(JSONObject().put("tree", tree), "amzxyz/rime-wanxiang", "dicts/", "a".repeat(40))
    }
    @Test fun onlyUnambiguousSourceNamesAreOffered() {
        assertEquals(listOf("unique"), tree("A/common", "B/common", "unique").map { it.id })
    }

    @Test fun oversizedSourceIsRejectedBeforeInstallation() {
        val item = tree("test").single()
        val store = PublicDictionaryStore(context)
        val loader = DictionaryDownloads(context, transport, catalog, store, BuiltInDictionaryStore(context, store))
        assertThrows(IllegalArgumentException::class.java) {
            loader.install(DictionarySource.WANXIANG, item.copy(address = item.address.padEnd(2049, 'x'))) { _, _ -> }
        }
        assertEquals(0, downloads)
        assertTrue(store.list().isEmpty())
    }

    @Test fun installedDictionarySurvivesReceiptWriteFailure() {
        val item = tree("source").single()
        val store = PublicDictionaryStore(context)
        val loader = DictionaryDownloads(context, transport, catalog, store, BuiltInDictionaryStore(context, store))
        val obstruction = File(context.noBackupFilesDir, "dictionary-sources")
        check(obstruction.createNewFile())
        try {
            val result = loader.install(DictionarySource.WANXIANG, item.copy(address = item.address.padEnd(2048, 'x'))) { _, _ -> }
            assertEquals(DictionaryDownloads.InstallResult.SOURCE_NOT_SAVED, result)
            assertTrue(PublicDictionaryStore(context).list().single().enabled)
        } finally { obstruction.delete() }
        assertEquals(DictionaryDownloads.InstallResult.INSTALLED,
            loader.install(DictionarySource.WANXIANG, item) { _, _ -> })
        assertEquals(DictionaryDownloads.InstallResult.INSTALLED, loader.redownload(store.list().single()) { _, _ -> })
        assertEquals(3, downloads)
    }

    @Test fun assignmentsAreParsedBeforeWhitespaceColumns() {
        dictionary("zh", "hao = 好\nma : 吗\nni=你\nwo=two words\nfoo\t=\nbar=:\nempty = \n").create().use { engine ->
            engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
            for ((code, text) in mapOf("hao" to "好", "ma" to "吗", "ni" to "你",
                "wo" to "two words", "foo" to "=", "bar" to ":")) {
                engine.reset()
                code.forEach { engine.handle(EngineKey.Character(it.toString())) }
                assertTrue(engine.snapshot.candidates.single().text == text)
            }
        }
    }
    @Test fun exactRankSurvivesKeyboardLayoutChanges() {
        val graph = (org.robolectric.RuntimeEnvironment.getApplication() as ZeroInputApplication).graph
        for ((layout, code) in listOf(
            ChineseInputOptions() to "ming",
            ChineseInputOptions() to "ming'",
            ChineseInputOptions(doublePinyinScheme = DoublePinyinScheme.MICROSOFT) to "m;",
            ChineseInputOptions(doublePinyinScheme = DoublePinyinScheme.ZIRANMA) to "my",
            ChineseInputOptions(keyboardLayout = ChineseKeyboardLayout.NINE_KEY) to "6464",
        )) {
            val options = layout
            val lexicon = UserLexiconRepository(MemoryStore())
            val edits = DictionaryEditRepository(MemoryStore())
            edits.save(DictionaryEdit("fixture", null, DictionaryWord("茗", "ming", 1)))
            val store = DictionaryPersonalizationStore(lexicon, edits, { setOf("fixture") }, { options })
            val editor = Editor()
            InputSessionController(editor, { graph.createDraftEngine(it, options) }, store).use { session ->
                session.start(EditorInfo().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT },
                    InputLanguage.CHINESE, PrivacyConfiguration())
                code.forEach { session.handle(InputCommand.Text(it.toString())) }
                assertTrue(DictionaryEditReading.match("ming", code, options) == DictionaryEditReading.Match.EXACT)
                val rank = session.state.snapshot.candidates.indexOfFirst { it.text == "茗" }
                assertTrue(rank >= 0)
                assertEquals(0, rank)
            }
        }
    }
    @Test fun explicitBoundariesSurviveReadingFilters() {
        val options = ChineseInputOptions()
        val lexicon = UserLexiconRepository(MemoryStore())
        val edits = DictionaryEditRepository(MemoryStore())
        edits.save(DictionaryEdit("fixture", DictionaryWord("西安", "xian", 1), null))
        val store = DictionaryPersonalizationStore(lexicon, edits, { setOf("fixture") }, { options })
        lexicon.addPhrase("xi'an", "西安", InputLanguage.CHINESE)
        assertEquals(1, lexicon.suggestionsFor("xi'an", InputLanguage.CHINESE, 8).size)
        assertFalse(DictionaryEditReading.matches("xian", "xi'an", options))
        assertFalse(store.suggestionsFor("xi'an", InputLanguage.CHINESE, 8).isEmpty())
    }
    @Test fun unrelatedEditsPreserveShortcutMatching() {
        val lexicon = UserLexiconRepository(MemoryStore())
        val edits = DictionaryEditRepository(MemoryStore())
        val store = DictionaryPersonalizationStore(lexicon, edits, { setOf("fixture") }, { ChineseInputOptions() })
        lexicon.addPhrase("ıa", "甲", InputLanguage.CHINESE)
        lexicon.addPhrase("İa", "乙", InputLanguage.CHINESE)
        lexicon.addPhrase("ia", "丙", InputLanguage.CHINESE)
        val queries = listOf("i", "I", "ı", "İ", "ia", "IA", "İa", "ıa")
        fun matches() = queries.map { query ->
            store.suggestionsFor(query, InputLanguage.CHINESE, 8).map { it.id to it.exactMatch }
        }
        val expected = matches()
        edits.save(DictionaryEdit("fixture", null, DictionaryWord("丁", "ding", 1)))
        assertEquals(expected, matches())
    }
    private fun dictionary(tag: String, rows: String): LanguagePackEngineFactory {
        val file = directory.newFile("dict-" + directory.root.listFiles().orEmpty().size + ".txt")
        file.writeText(rows)
        val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val manifest = LanguagePackManifest(1, "test", "Test", tag, "1", "test",
            listOf(LanguagePackFile(file.name, hash, file.length())))
        return LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory.root))
    }
    private class Editor : EditorConnection {
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun commitText(text: String) = true
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = Unit
    }
    private class MemoryStore : EncryptedStore {
        var reads = 0
        private var bytes: ByteArray? = null
        override fun read(): ByteArray? { reads++; return bytes?.copyOf() }
        override fun write(plaintext: ByteArray) { bytes = plaintext.copyOf(); plaintext.fill(0) }
        override fun delete(deleteKey: Boolean) { bytes = null }
    }
}
