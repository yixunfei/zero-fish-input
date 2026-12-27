package dev.zeroinput.ime.core

import dev.zeroinput.engine.api.*
import java.util.TreeMap

/** Keep resolved pages during a cache miss only while their dictionary filters remain valid. */
internal class PersonalCandidatePaging {
    private var input = ""
    private var composition = ""
    private var fixedSegment = false
    private var offset = 0
    private var requested = 0
    private var page = PersonalSuggestionPage()
    private var first = PersonalSuggestionPage()
    private val pages = TreeMap<Int, PersonalSuggestionPage>()
    private var revision: Long? = null
    var editsApplied = false
        private set
    var editsPending = false
        private set
    var hasPersonalPriority = false
        private set
    val isBrowsing: Boolean get() = offset > 0

    fun filtersRevoked(store: PersonalizationStore): Boolean =
        revision != null && store is PagedPersonalizationStore && !canSelect(store)

    fun canSelect(store: PersonalizationStore): Boolean {
        val displayed = revision ?: return false
        if (store !is PagedPersonalizationStore) return true
        return recoverable { store.canSelectSuggestion(displayed) }.getOrDefault(false)
    }

    fun clear() {
        editsApplied = false
        editsPending = false
        hasPersonalPriority = false
        input = ""
        composition = ""
        fixedSegment = false
        offset = 0
        requested = 0
        page = PersonalSuggestionPage()
        first = page
        pages.clear()
        revision = null
    }

    private fun unverified(native: EngineSnapshot): EngineSnapshot {
        // A later cache miss may use the same revision. It must not resurrect these pages.
        clear()
        editsPending = true
        return native.copy(candidates = emptyList(), highlightedIndex = 0)
    }

    fun changePage(direction: PageDirection, native: EngineSnapshot): Boolean {
        if (direction == PageDirection.PREVIOUS) {
            val start = pages.firstKeyOrNull()
            // Take over paging back only while the merged first page has been
            // evicted by deeper browsing (start > 0); then the native first
            // page is not stored and the engine cannot provide it.  Walking
            // back reaches offset 0, which re-stores and re-merges the native
            // first page.  While the merged first page is still cached the
            // previous edge belongs to the engine, so decline here.
            if (start != null && start > 0) {
                requested = (start - PAGE_SIZE).coerceAtLeast(0)
                return true
            }
            // The cached personal rows remain visible while the native window
            // moves. Its paging edge now owns NEXT until native exhaustion.
            offset = 0
            requested = 0
            return false
        }
        val last = pages.lastEntry()
        if (direction == PageDirection.NEXT && (offset > 0 || !native.hasNextPage) && last?.value?.hasMore == true) {
            requested = last.key + PAGE_SIZE
            return true
        }
        if (native.hasNextPage) {
            offset = 0
            requested = 0
        }
        return false
    }

    fun publish(native: EngineSnapshot, store: PersonalizationStore, language: InputLanguage,
        allowed: Boolean, promotionThreshold: Int = 1, normalize: (String) -> String?): EngineSnapshot {
        hasPersonalPriority = false
        if (!allowed || native.rawInput.isBlank()) { clear(); return native }
        if (input != native.rawInput || composition != native.composition || fixedSegment != native.canUndoSelection) {
            clear()
            input = native.rawInput
            composition = native.composition
            fixedSegment = native.canUndoSelection
        }
        val query = recoverable {
            (store as? PagedPersonalizationStore)?.suggestionPage(input, language, requested, PAGE_SIZE)
                ?: PersonalSuggestionPage(store.suggestionsFor(input, language, PAGE_SIZE))
        }.getOrElse {
            // Only paged Chinese lookups can carry dictionary suppression metadata.
            if (language == InputLanguage.CHINESE && store is PagedPersonalizationStore) return unverified(native)
            PersonalSuggestionPage()
        }
        if (query.editsUnproven) return unverified(native)
        // Whole-input rows cannot replace a segment the user already selected.
        // Keep the query's dictionary suppression metadata for the native rows.
        val loaded = if (fixedSegment) query.copy(items = emptyList(), hasMore = false) else query
        if (revision != null && revision != loaded.revision) {
            val wasFirstPage = requested == 0
            offset = 0
            requested = 0
            page = PersonalSuggestionPage()
            first = page
            pages.clear()
            // A changed revision invalidates every stored page.  Adopt the new
            // revision even while its replacement query is still pending, so a
            // later resolution of the same revision is not mistaken for yet
            // another change and hidden again.
            revision = loaded.revision
            if (!wasFirstPage) return publish(native, store, language, allowed, promotionThreshold, normalize)
        }
        revision = loaded.revision
        editsApplied = loaded.dictionaryEditsApplied
        if (loaded.ready) {
            val goingBack = requested < offset
            offset = requested
            page = loaded
            if (offset == 0) first = loaded
            pages[offset] = loaded
            while (pages.size > MAX_PAGES) {
                if (goingBack) pages.pollLastEntry() else pages.pollFirstEntry()
            }
        }
        fun rows(page: PersonalSuggestionPage) = page.items.mapNotNull { term ->
            normalize(term.text)?.let { Candidate("personal:${term.id}", it, "个人词组", term.frequency, term.input) }
        }
        // Once the merged first page leaves the window, engine rows are kept only
        // for backward navigation. They must not hide matching personal choices.
        val includesNative = pages.isEmpty() || pages.firstKey() == 0
        val visibleNative = if (!includesNative) emptyList() else native.candidates.filterNot {
            if (it.input.isBlank()) it.text in loaded.suppressedDictionaryTexts else
                "${it.text}\t${it.input.replace('\'', ' ').trim()}" in loaded.suppressedDictionaryEntries ||
                    "${it.text}\t" in loaded.suppressedDictionaryEntries
        }
        // Rerank the initial personal page with the native window. A later
        // personal page appends rows without moving earlier choices.
        val items = if (includesNative) {
            val frequencies = nativeFrequencies(store, visibleNative, language)
            val personal = rows(first)
            // Deduplication preserves native selection IDs. Track the personal
            // priority separately so optional model scoring cannot undo it.
            hasPersonalPriority = personal.any { it.score >= promotionThreshold } ||
                frequencies.values.any { it >= promotionThreshold }
            val exact = first.items.filter { it.exactMatch ?: (it.input == input) }
                .mapTo(HashSet()) { "personal:${it.id}" }
            val ranked = PersonalCandidateRanking.merge(visibleNative, personal, input, promotionThreshold, frequencies, exact)
            ranked + pages.tailMap(0, false).values.flatMap(::rows)
        } else pages.values.flatMap(::rows)
        val nativeTexts = visibleNative.mapTo(HashSet(), Candidate::text)
        val personalTexts = HashSet<String>()
        val distinctItems = items.filter { !it.id.startsWith("personal:") ||
            it.text !in nativeTexts && personalTexts.add(it.text) }.distinctBy(Candidate::id)
        // Management can revoke a page during normalization or frequency lookup.
        if (language == InputLanguage.CHINESE && store is PagedPersonalizationStore && !canSelect(store)) {
            return unverified(native)
        }
        val highlightedId = native.candidates.getOrNull(native.highlightedIndex)?.id
        // "Previous" is a personal affordance only while the merged first
        // page has been evicted by deeper browsing (changePage then owns it);
        // while the native first page is still cached the previous edge
        // belongs to the engine.
        val hasPrevious = pages.isNotEmpty() && pages.firstKey() > 0
        return native.copy(candidates = distinctItems, highlightedIndex = if (distinctItems.firstOrNull()?.id?.startsWith("personal:") == true ||
            offset > 0 || editsApplied || distinctItems.firstOrNull()?.text != visibleNative.firstOrNull()?.text) 0 else
            distinctItems.indexOfFirst { it.id == highlightedId }.coerceAtLeast(0),
            hasPreviousPage = hasPrevious || includesNative && native.hasPreviousPage,
            hasNextPage = native.hasNextPage || (pages.lastEntry()?.value ?: first).hasMore)
    }

    private fun TreeMap<Int, PersonalSuggestionPage>.firstKeyOrNull(): Int? = firstEntry()?.key

    private fun nativeFrequencies(store: PersonalizationStore, native: List<Candidate>,
        language: InputLanguage): Map<String, Int> {
        val lookup = store as? PersonalFrequencyStore ?: return emptyMap()
        // The engine window contains at most six pages of ten candidates. Only
        // exact lookups of these already-public values touch the prepared mirror.
        return native.take(60).map(Candidate::text).distinct().chunked(PersonalFrequencyStore.MAX_LOOKUP)
            .flatMap { words -> recoverable { lookup.frequenciesFor(words, language) }.getOrDefault(emptyMap()).entries }
            .associate { it.toPair() }
    }

    companion object { const val PAGE_SIZE = 8; const val MAX_PAGES = 6 }
}
