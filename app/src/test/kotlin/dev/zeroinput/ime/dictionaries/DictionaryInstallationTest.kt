package dev.zeroinput.ime.dictionaries

import dev.zeroinput.ime.download.GitHubRoute
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import dev.zeroinput.engine.dictionary.importer.PublicDictionaryEntry
import dev.zeroinput.engine.dictionary.importer.RimeTextDictionaryParser
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.languagepack.BuiltInDictionaryStore
import dev.zeroinput.languagepack.PublicDictionaryStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DictionaryInstallationTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getNoBackupFilesDir(): File = temporary.root
    }
    private val downloads by lazy { PublicDictionaryStore(context) }
    private val bundled by lazy { BuiltInDictionaryStore(context, downloads) }

    @Test fun commentLikeTextCannotPublishAPartialDictionaryOrReplaceThePreviousVersion() {
        val parser = RimeTextDictionaryParser()
        fun install(rows: String) = downloads.install("fixture", "test", "WANXIANG", "1",
            "---\nname: test\nversion: '1'\ncolumns: [code, text, weight]\n...\n$rows".byteInputStream(), parser)
        val good = "han\t汉#\t17\n"
        val bad = "han\t#汉\t1\n"
        assertThrows(IllegalArgumentException::class.java) { install(bad) }
        assertTrue(downloads.list().isEmpty())
        val original = install(good)
        for (rows in listOf(bad, good + bad, bad + good)) {
            assertThrows(IllegalArgumentException::class.java) { install(rows) }
            assertEquals(listOf(original), downloads.list())
            val entries = mutableListOf<PublicDictionaryEntry>()
            downloads.withDictionaryInput(original.id) { parser.parse(it, entries::add) }
            assertEquals(listOf(PublicDictionaryEntry("汉#", "han", 17)), entries)
        }
    }

    @Test fun staleRedownloadCannotContactTheSourceForADeletedTable() {
        val table = "jichu"
        var attempts = 0
        val transport = object : DictionaryFileDownload {
            override fun download(address: String, target: File, limit: Long, timeoutMillis: Long, route: GitHubRoute, progress: (Long, Long) -> Unit) {
                attempts++
                error("Fixture download unavailable")
            }
        }
        val loader = DictionaryDownloads(context, transport, DictionaryCatalog(context.cacheDir, transport), downloads, bundled)
        bundled.remove(table)
        assertThrows(IllegalStateException::class.java) { loader.redownloadBuiltIn(table) { _, _ -> } }
        assertEquals(0, attempts)
        assertThrows(IllegalStateException::class.java) { bundled.setEnabled(table, true) }
        assertThrows(IllegalStateException::class.java) {
            bundled.installReplacement(table, "---\nname: test\n...\n汉\than\t17\n".byteInputStream())
        }
        assertTrue(downloads.list().isEmpty())
        assertTrue(bundled.list().single { it.table == table }.deleted)
        bundled.restore(table)
        assertThrows(IllegalStateException::class.java) { loader.redownloadBuiltIn(table) { _, _ -> } }
        assertEquals(1, attempts)
        assertTrue(bundled.list().single { it.table == table }.enabled)
    }

    @Test fun selectingADeletedTableOnlyOffersOfflineRestoration() {
        val page = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = page.get()
        activity.setTheme(R.style.Theme_ZeroInput)
        page.setup()
        val graph = (activity.application as ZeroInputApplication).graph
        var open: (() -> Unit)? = null
        val rows = DictionaryManagementRows(activity, graph, { _, action -> open = action },
            { _, _ -> fail() }, { fail() }, { _, _ -> fail() }, { _, _, _ -> fail() })
        try {
            bundled.remove("jichu")
            val item = bundled.list().single { it.table == "jichu" }
            rows.builtIn(item, graph.dictionaryEdits.displayed(listOf(item.id)).getValue(item.id))
            checkNotNull(open).invoke()
            val dialog = checkNotNull(ShadowDialog.getLatestDialog())
            fun labels(view: View): List<String> = when (view) {
                is ViewGroup -> (0 until view.childCount).flatMap { labels(view.getChildAt(it)) }
                is TextView -> listOf(view.text.toString())
                else -> emptyList()
            }
            val visible = labels(checkNotNull(dialog.window).decorView)
            assertTrue(activity.getString(R.string.dictionary_offline_restore) in visible)
            for (label in listOf(R.string.dictionary_redownload, R.string.dictionary_restore_original,
                    R.string.dictionary_entries, R.string.dictionary_rename, R.string.public_dictionary_remove)) {
                assertFalse(activity.getString(label) in visible)
            }
        } finally {
            rows.close()
            page.pause().stop().destroy()
        }
    }
}
