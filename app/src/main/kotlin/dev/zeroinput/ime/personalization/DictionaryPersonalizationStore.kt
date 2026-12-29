package dev.zeroinput.ime.personalization

import dev.zeroinput.engine.api.*
import dev.zeroinput.engine.rime.DictionaryEditReading
import dev.zeroinput.userdata.DictionaryEdit
import dev.zeroinput.userdata.DictionaryEditRepository
import dev.zeroinput.userdata.DictionaryWord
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
    private data class Ranked(val row: PersonalSuggestion, val exact: Boolean)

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
            it to DictionaryEditReading.displayText(it.text, script)
        }
        // Prepare exact suppression sets once on the worker. Cache misses only
        // read these immutable sets, so they need not hide every native row.
        val snapshot = suppressionPage(originals, selected.isNotEmpty())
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
        // Entry keys do not depend on the query. Only rows without a known reading
        // need a prefix-specific text filter, computed here on the worker.
        val filters = filtering ?: suppressionPage(originals, true)
        val hidden = buildSet {
            for ((word, text) in originals) {
                if (word.reading.isEmpty() || DictionaryEditReading.matches(word.reading, input, configuration)) add(text)
            }
        }
        val hiddenEntries = filters.suppressedDictionaryEntries
        val hiddenCodes = indexEncodedReadings(originals, configuration)
        val frequencies = lexicon.frequencyLookupSnapshot()
        val replacements = selected.mapNotNull { entry ->
            val word = entry.replacement ?: return@mapNotNull null
            val match = DictionaryEditReading.match(word.reading, input, configuration)
            if (match == DictionaryEditReading.Match.NONE) return@mapNotNull null
            val text = DictionaryEditReading.displayText(word.text, configuration.script)
            val learnedFrequency = frequencies.frequenciesFor(listOf(text), language)[text] ?: 0
            val row = PersonalSuggestion(entry.selectionId(text),
                text, maxOf(word.weight, learnedFrequency), normalizedReading(word.reading), match == DictionaryEditReading.Match.EXACT)
            Ranked(row, match == DictionaryEditReading.Match.EXACT)
        }
        val rank = compareByDescending<Ranked> { it.exact }.thenByDescending { it.row.frequency }
        val learnedTerms = lexicon.list(language).filter { it.shortcut.lowercase(Locale.ROOT).startsWith(input) }
            .sortedWith(compareByDescending<UserTerm> { it.shortcut.lowercase(Locale.ROOT) == input }
                .thenByDescending { it.frequency }.thenByDescending { it.lastUsedEpochMillis }.thenBy { it.id })
        val learned = learnedTerms.mapNotNull { term ->
            val text = DictionaryEditReading.displayText(term.value, configuration.script)
            val shortcut = normalizedReading(term.shortcut)
            if ("$text\t" in hiddenEntries || "$text\t${segmentedReading(term.shortcut)}" in hiddenEntries ||
                matchesEncodedReading(text, term.shortcut, shortcut, configuration, hiddenCodes)) return@mapNotNull null
            val exact = term.shortcut.lowercase(Locale.ROOT) == input
            Ranked(PersonalSuggestion(term.id, text, term.frequency, term.shortcut, exact), exact)
        }
        // Compare exactness before collapsing display duplicates. For the same match quality,
        // keep the explicit override even if a learned script variant carries a higher weight.
        val values = (replacements.sortedWith(rank.thenBy { it.row.id }) +
            learned).sortedByDescending { it.exact }.distinctBy { it.row.text }.sortedWith(rank).take(20000)
        return filters.copy(items = values.drop(offset).take(limit).map { it.row }, hasMore = values.size > offset + limit,
            ready = true, suppressedDictionaryTexts = filters.suppressedDictionaryTexts.takeIf { it == hidden } ?: hidden)
    }

    private fun suppressionPage(originals: List<Pair<DictionaryWord, String>>, applied: Boolean): PersonalSuggestionPage {
        val canonical = buildSet {
            for ((word, text) in originals) add("$text\t${word.reading}")
        }
        // A compact alias is only for ambiguous codes. In particular, an explicit
        // one-syllable reading must not match a deletion with two syllables.
        val entries = if (originals.none { ' ' in it.first.reading }) canonical else buildSet {
            addAll(canonical)
            for ((word, text) in originals) {
                if (' ' in word.reading) add("$text\t${normalizedReading(word.reading)}")
            }
        }
        return PersonalSuggestionPage(ready = false, dictionaryEditsApplied = applied,
            suppressedDictionaryTexts = buildSet { originals.forEach { add(it.second) } },
            suppressedDictionaryEntries = entries, suppressedCanonicalEntries = canonical)
    }

    private fun segmentedReading(value: String) = value.lowercase(Locale.ROOT).replace('\'', ' ').trim()

    private fun normalizedReading(value: String) = value.lowercase(Locale.ROOT).replace(" ", "").replace("'", "")

    /** Index complete physical codes once on the worker. Keep native suppression keyed by canonical reading. */
    private fun indexEncodedReadings(
        originals: List<Pair<DictionaryWord, String>>,
        configuration: ChineseInputOptions,
    ): Map<String, List<String>> {
        val codes = HashMap<String, MutableList<String>>()
        for ((word, text) in originals) {
            val code = DictionaryEditReading.fullCode(word.reading, configuration) ?: continue
            codes.getOrPut("$text\t$code") { mutableListOf() }.add(word.reading)
        }
        return codes
    }

    private fun matchesEncodedReading(text: String, raw: String, compact: String, configuration: ChineseInputOptions,
        codes: Map<String, List<String>>): Boolean {
        if (codes.isEmpty()) return false
        // Nine-key codes can contain already resolved syllables. Only use the digits to narrow the
        // lookup, then verify those letters and each explicit boundary against the original reading.
        val code = if (configuration.keyboardLayout == ChineseKeyboardLayout.NINE_KEY)
            DictionaryEditReading.fullCode(compact, configuration) else compact
        val readings = codes["$text\t$code"] ?: return false
        return readings.any { DictionaryEditReading.match(it, raw, configuration) == DictionaryEditReading.Match.EXACT }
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
