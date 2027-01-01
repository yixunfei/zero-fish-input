package dev.zeroinput.ime.dictionaries

import android.content.Context
import dev.zeroinput.engine.dictionary.importer.PublicPinyin
import dev.zeroinput.engine.dictionary.importer.RimeTextDictionaryParser
import dev.zeroinput.engine.rime.BundledDictionaryReader
import dev.zeroinput.languagepack.PublicDictionaryStore
import dev.zeroinput.userdata.DictionaryEdit
import dev.zeroinput.userdata.DictionaryEditRepository
import dev.zeroinput.userdata.DictionaryWord
import dev.zeroinput.userdata.DictionaryEdits
import java.io.InputStream

internal data class DictionaryEntryRow(val entry: DictionaryEdit, val isLocal: Boolean) {
    val displayedEdit get() = entry.takeIf { isLocal }
}

internal data class DictionaryEntryPage(val entries: List<DictionaryEntryRow>, val hasMore: Boolean, val generation: Long)

/** Bounded results, no plaintext index/cache; scans only on the cancellable settings worker. */
internal class DictionaryEntrySearch(
    private val readOriginal: (String, (InputStream) -> Unit) -> Unit,
    private val edits: DictionaryEditRepository,
) {
    constructor(context: Context, originals: PublicDictionaryStore, edits: DictionaryEditRepository) : this(
        { id, consume ->
            if (!id.startsWith("builtin_") || originals.list().any { it.id == id }) {
                originals.withDictionaryInput(id, consume)
            } else BundledDictionaryReader(context.applicationContext).withInput(id.removePrefix("builtin_"), consume)
        }, edits,
    )

    fun search(id: String, query: String, offset: Int, changesOnly: Boolean): DictionaryEntryPage {
        require(query.length <= 256 && offset in 0..(RimeTextDictionaryParser.MAX_ENTRIES + DictionaryEdits.MAX_ENTRIES))
        checkCancelled()
        val readingQuery = PublicPinyin.normalize(query).replace(" ", "")
        val generation = edits.generation()
        val changes = edits.read().entries.filter { it.dictionaryId == id }
        val changedKeys = changes.mapTo(HashSet()) { it.key }
        val result = ArrayList<DictionaryEntryRow>()
        var found = 0
        fun add(edit: DictionaryEdit, local: Boolean) {
            checkCancelled()
            val word = edit.replacement ?: edit.original ?: return
            if (!word.text.contains(query, ignoreCase = true) &&
                (readingQuery.isEmpty() || !word.reading.replace(" ", "").contains(readingQuery))) return
            if (found++ >= offset) result += DictionaryEntryRow(edit, local)
            if (result.size > PAGE_SIZE) throw PageFull()
        }
        try {
            // Retained overrides remain active even when an upstream revision drops
            // their original row. Always expose them so they can be edited or undone.
            changes.forEach { add(it, local = true) }
            checkCancelled()
            if (!changesOnly) readOriginal(id) { input ->
                RimeTextDictionaryParser().parse(input) { entry ->
                    // Public originals may contain format characters disallowed in private edits.
                    val word = try {
                        DictionaryWord(entry.text, entry.reading, entry.weight.toInt())
                    } catch (_: IllegalArgumentException) {
                        return@parse
                    }
                    val row = DictionaryEdit(id, word, word)
                    if (row.key !in changedKeys) add(row, local = false)
                }
            }
        } catch (_: PageFull) { /* Public data was already verified before this paged read. */ }
        if (generation != edits.generation()) throw java.util.concurrent.CancellationException()
        return DictionaryEntryPage(result.take(PAGE_SIZE), result.size > PAGE_SIZE, generation)
    }

    private fun checkCancelled() {
        if (Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
    }

    private class PageFull : RuntimeException(null, null, false, false)
    companion object { const val PAGE_SIZE = 40 }
}
