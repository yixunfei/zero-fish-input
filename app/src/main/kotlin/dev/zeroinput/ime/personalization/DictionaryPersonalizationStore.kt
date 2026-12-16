package dev.zeroinput.ime.personalization

import dev.zeroinput.engine.api.*
import dev.zeroinput.engine.rime.DictionaryEditReading
import dev.zeroinput.userdata.DictionaryEdit
import dev.zeroinput.userdata.DictionaryEditRepository
import dev.zeroinput.userdata.UserLexiconRepository
import dev.zeroinput.userdata.UserTerm
import java.util.Locale

/** Invoked only by QueuedPersonalizationStore, after the editor's privacy gate. */
internal class DictionaryPersonalizationStore(
    private val lexicon: UserLexiconRepository,
    private val edits: DictionaryEditRepository,
    private val activeIds: () -> Set<String>,
    private val options: () -> ChineseInputOptions,
) : PagedPersonalizationStore, PersonalFrequencyStore {
    @Volatile private var filtering: PersonalSuggestionPage? = null
    private val requiresFiltering: Boolean get() = filtering?.dictionaryEditsApplied ?: true
    private val preparationLock = Any()
    private var preparationRevision = 0L

    fun prepare() {
        val revision = synchronized(preparationLock) { preparationRevision }
        val active = activeIds()
        val selected = edits.read().entries.filter { it.dictionaryId in active }
        val script = options().script
        val originals = selected.mapNotNull { it.original }.map {
            DictionaryEditReading.displayText(it.text, script) to it.reading.replace(" ", "").replace("'", "")
        }
        // Prepare exact suppression sets once on the worker. Cache misses only
        // read these immutable sets, so they need not hide every native row.
        val snapshot = PersonalSuggestionPage(ready = false, dictionaryEditsApplied = selected.isNotEmpty(),
            suppressedDictionaryTexts = originals.mapTo(HashSet()) { it.first },
            suppressedDictionaryEntries = originals.mapTo(HashSet()) { "${it.first}\t${it.second}" })
        synchronized(preparationLock) { if (revision == preparationRevision) filtering = snapshot }
    }

    fun invalidate() = synchronized(preparationLock) {
        preparationRevision++
        filtering = null
        lexicon.releaseSnapshot()
    }

    /** No storage access or scans on the input thread. Unknown edits fail closed. */
    fun pendingPage(revision: Long, usePreparedFilters: Boolean): PersonalSuggestionPage {
        if (usePreparedFilters) filtering?.let { return it.copy(revision = revision) }
        return PersonalSuggestionPage(ready = false, revision = revision, dictionaryEditsApplied = true, editsUnproven = true)
    }

    override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int): PersonalSuggestionPage {
        require(limit in 0..50 && offset in 0..20000)
        val input = prefix.trim().lowercase(Locale.ROOT)
        if (input.isEmpty() || limit == 0) return PersonalSuggestionPage()
        if (language != InputLanguage.CHINESE || !requiresFiltering) return lexicon.suggestionPage(prefix, language, offset, limit)
        val configuration = options()
        val active = activeIds()
        val selected = edits.read().entries.filter { it.dictionaryId in active }
        if (selected.isEmpty()) return lexicon.suggestionPage(prefix, language, offset, limit)
        val originals = selected.mapNotNull { it.original }.map {
            it to DictionaryEditReading.displayText(it.text, configuration.script)
        }
        val hidden = originals.filter { (word, _) -> word.reading.isEmpty() || DictionaryEditReading.matches(word.reading, input, configuration) }
            .mapTo(HashSet()) { it.second }
        val hiddenEntries = originals.mapTo(HashSet()) { (word, text) -> "$text\t${word.reading.replace(" ", "")}" }
        val frequencies = lexicon.frequencyLookupSnapshot()
        val replacements = selected.mapNotNull { entry ->
            val word = entry.replacement ?: return@mapNotNull null
            if (!DictionaryEditReading.matches(word.reading, input, configuration)) return@mapNotNull null
            val text = DictionaryEditReading.displayText(word.text, configuration.script)
            val learnedFrequency = frequencies.frequenciesFor(listOf(text), language)[text] ?: 0
            PersonalSuggestion(entry.selectionId(text),
                text, maxOf(word.weight, learnedFrequency), word.reading.replace(" ", ""))
        }
        val rank = compareByDescending<PersonalSuggestion> { it.input.equals(input, ignoreCase = true) }
            .thenByDescending { it.frequency }
        val learnedTerms = lexicon.list(language).filter { it.shortcut.startsWith(input, ignoreCase = true) }
            .sortedWith(compareByDescending<UserTerm> { it.shortcut.equals(input, ignoreCase = true) }
                .thenByDescending { it.frequency }.thenByDescending { it.lastUsedEpochMillis }.thenBy { it.id })
        val learned = learnedTerms.mapNotNull { term ->
            val text = DictionaryEditReading.displayText(term.value, configuration.script)
            if (text in hidden) null else PersonalSuggestion(term.id, text, term.frequency, term.shortcut)
        }
        // Preserve an override's selection route on duplicates, then rank the
        // combined pool before slicing: low-weight edits must not crowd learned
        // exact matches out of the first page. Stable ties retain lexicon recency.
        val values = (replacements.sortedWith(compareByDescending<PersonalSuggestion> { it.frequency }.thenBy { it.id }) +
            learned).distinctBy { it.text }.sortedWith(rank).take(20000)
        return PersonalSuggestionPage(values.drop(offset).take(limit), values.size > offset + limit,
            suppressedDictionaryTexts = hidden, suppressedDictionaryEntries = hiddenEntries, dictionaryEditsApplied = selected.isNotEmpty())
    }

    override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = suggestionPage(prefix, language, 0, limit).items
    override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) =
        lexicon.learn(shortcut, value, language, learningAllowed)
    override fun learnIfCurrent(shortcut: String, value: String, language: InputLanguage, current: () -> Boolean) =
        lexicon.learnIfCurrent(shortcut, value, language, current)

    override fun recordUse(id: String, learningAllowed: Boolean) {
        if (learningAllowed) recordUseIfCurrent(id) { true }
    }

    override fun recordUseIfCurrent(id: String, current: () -> Boolean) {
        if (!current()) return
        if (!id.startsWith("dictionary:")) {
            lexicon.recordUseIfCurrent(id, current)
            return
        }
        // Convert only the matching edit. Its original key survives replacement changes.
        val active = activeIds()
        val entry = edits.read().entries.firstOrNull {
            it.dictionaryId in active && id.startsWith(it.selectionPrefix)
        } ?: return
        val word = entry.replacement ?: return
        val displayed = DictionaryEditReading.displayText(word.text, options().script)
        if (id != entry.selectionId(displayed)) return
        lexicon.learnIfCurrent(word.reading.replace(" ", ""), displayed, InputLanguage.CHINESE, current)
    }

    // Dictionary fields cannot contain tabs. Weight changes do not change what was selected.
    private val DictionaryEdit.selectionPrefix get() = "dictionary:$dictionaryId:$key\t"
    private fun DictionaryEdit.selectionId(displayed: String) =
        "$selectionPrefix${requireNotNull(replacement).reading}\t$displayed"

    override fun frequenciesFor(words: List<String>, language: InputLanguage) = lexicon.frequenciesFor(words, language)
    override fun frequencyLookupSnapshot() = lexicon.frequencyLookupSnapshot()
    override fun clear() {
        invalidate()
        try { lexicon.clear() } finally { edits.clear() }
        prepare()
    }
}
