package dev.zeroinput.engine.api

data class PersonalSuggestionPage(
    val items: List<PersonalSuggestion> = emptyList(),
    val hasMore: Boolean = false,
    val ready: Boolean = true,
    val revision: Long = 0,
    /** Local dictionary edits for this reading; never supplied in a private editor. */
    val dictionaryEditsApplied: Boolean = false,
    val suppressedDictionaryTexts: Set<String> = emptySet(),
    /** Text + tab + reading, including aliases for engines without syllable boundaries. */
    val suppressedDictionaryEntries: Set<String> = emptySet(),
    /** Suppression metadata is not prepared; distinct from a pending suggestion query. */
    val editsUnproven: Boolean = false,
    /** Exact dictionary keys when the compact spelling aliases more than one reading. */
    val suppressedCanonicalEntries: Set<String> = suppressedDictionaryEntries,
) {
    fun suppresses(candidate: Candidate): Boolean {
        val reading = candidate.dictionaryReading
        if (reading == null && candidate.input.isBlank()) return candidate.text in suppressedDictionaryTexts
        val entries = if (reading == null) suppressedDictionaryEntries else suppressedCanonicalEntries
        if (entries.isEmpty()) return false
        val key = reading ?: candidate.input.replace('\'', ' ').trim()
        return "${candidate.text}\t$key" in entries || "${candidate.text}\t" in entries
    }
}

/** Offset is relative to one stable, deterministically ranked query revision. */
interface PagedPersonalizationStore : PersonalizationStore {
    fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int): PersonalSuggestionPage

    /** Non-blocking check for removed or replaced rows before a refresh reaches the editor. */
    fun canSelectSuggestion(revision: Long): Boolean = true
}
