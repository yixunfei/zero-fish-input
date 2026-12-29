package dev.zeroinput.languagepack

import android.content.Context
import android.util.AtomicFile
import dev.zeroinput.engine.dictionary.importer.RimeTextDictionaryParser
import dev.zeroinput.engine.api.PublicDictionaryFile
import dev.zeroinput.engine.api.PublicDictionarySnapshot
import dev.zeroinput.engine.api.PublicDictionarySource
import org.json.JSONObject
import java.io.File
import java.io.InputStream

data class BuiltInDictionary(
    val table: String, val version: String, val enabled: Boolean, val deleted: Boolean,
    val bytes: Long, val replacement: InstalledPublicDictionary?,
) {
    val id: String get() = "builtin_$table"
    val required: Boolean get() = table == "zi"
}

/** Only public selection is stored here. User-authored names and entries belong to user-data. */
class BuiltInDictionaryStore(context: Context, private val downloads: PublicDictionaryStore) : PublicDictionarySource {
    private val assets = context.assets
    private val root = File(context.noBackupFilesDir, "builtin-dictionaries")
    private val state = AtomicFile(File(root, "selection.json"))
    private val lock = Any()
    private val catalog by lazy {
        assets.open("public-resources/bundled-dictionaries.json").bufferedReader().use { JSONObject(it.readText()) }
    }
    private val archives by lazy {
        assets.open("rime/dictionary-archives.json").bufferedReader().use { JSONObject(it.readText()).getJSONObject("files") }
    }
    var onPublished: () -> Unit = {}

    fun tables(): List<String> = catalog.getJSONArray("tables").let { array ->
        (0 until array.length()).map { array.getString(it) }.also {
            require(it.size == 16 && "zi" in it && it.distinct().size == it.size)
            require(it.all { name -> name.matches(Regex("[a-z]{1,16}")) })
        }
    }

    fun list(): List<BuiltInDictionary> = synchronized(lock) {
        val selection = readState()
        val installed = downloads.list().associateBy { it.id }
        tables().map { table ->
            val value = selection[table] ?: "enabled"
            BuiltInDictionary(table, catalog.getString("version"), value == "enabled", value == "deleted",
                archives.getJSONObject("dicts/$table.dict.yaml").getLong("bytes"), installed["builtin_$table"])
        }
    }

    fun setEnabled(table: String, enabled: Boolean) = mutate(table, if (enabled) "enabled" else "disabled")

    fun checkDownloadable(table: String) = synchronized(lock) {
        require(table in tables())
        check(readState()[table] != "deleted") { "Restore the bundled table first" }
    }

    /** Recheck under the selection lock in case the table was removed while the archive downloaded. */
    fun installReplacement(table: String, input: InputStream) = synchronized(lock) {
        checkDownloadable(table)
        downloads.install("builtin_$table", table, "WANXIANG", revision(), input, RimeTextDictionaryParser())
    }

    fun remove(table: String) = synchronized(lock) {
        require(table != "zi")
        mutate(table, "deleted")
        downloads.remove("builtin_$table")
    }

    fun restore(table: String) = synchronized(lock) {
        require(table in tables())
        restoreTables(setOf(table), disableExtras = false)
    }

    fun restoreAll(disableExtras: Boolean = false) = synchronized(lock) {
        restoreTables(tables().toSet(), disableExtras)
    }

    private fun restoreTables(tables: Set<String>, disableExtras: Boolean) {
        val restored = readState() - tables
        val replacementIds = tables.mapTo(HashSet()) { "builtin_$it" }
        var selectionSaved = false
        try {
            downloads.restoreBuiltIns(replacementIds, disableExtras) {
                saveSelection(restored)
                selectionSaved = true
            }
        } finally {
            // Never let a listener read a staged list. A failed final rename can still leave a saved selection.
            if (selectionSaved) onPublished()
        }
    }

    fun archiveAddress(): String = catalog.getJSONObject("archive").getString("url")
    fun archiveSha256(): String = catalog.getJSONObject("archive").getString("sha256")
    fun revision(): String = catalog.getString("revision")

    fun activeIds(): Set<String> = synchronized(lock) {
        list().filter { it.enabled }.mapTo(HashSet()) { it.id } +
            downloads.list().filter { it.enabled && !it.id.startsWith("builtin_") }.map { it.id }
    }

    override fun enabledFiles(): List<PublicDictionaryFile> = withSnapshot { it.extraFiles }

    override fun <T> withEnabledFiles(consume: (List<PublicDictionaryFile>) -> T): T = withSnapshot { consume(it.extraFiles) }

    override fun <T> withSnapshot(consume: (PublicDictionarySnapshot) -> T): T = synchronized(lock) {
        val disabled = readState().filterValues { it != "enabled" }.keys
        downloads.withEnabledFiles { files ->
            val replacements = files.filter { it.id.startsWith("builtin_") }
                .associateBy { it.id.removePrefix("builtin_") }
            require(replacements.keys.all { it in tables() })
            consume(PublicDictionarySnapshot(files.filterNot { it.id.startsWith("builtin_") }, disabled,
                replacements.filterKeys { it !in disabled }))
        }
    }

    private fun mutate(table: String, value: String) = synchronized(lock) {
        require(table in tables() && (table != "zi" || value == "enabled"))
        val current = readState().toMutableMap()
        check(current[table] != "deleted" || value == "deleted") { "Restore the bundled table first" }
        if (value == "enabled") current.remove(table) else current[table] = value
        saveSelection(current)
        onPublished()
    }

    private fun readState(): Map<String, String> {
        val json = state.readRegistry(4096) ?: return emptyMap()
        require(json is JSONObject)
        require(json.length() <= 16)
        return json.keys().asSequence().associateWith { key ->
            require(key in tables() && key != "zi")
            json.getString(key).also { require(it in setOf("disabled", "deleted")) }
        }
    }

    private fun saveSelection(values: Map<String, String>) {
        root.mkdirs()
        state.writeRegistry(JSONObject(values).toString())
    }
}
