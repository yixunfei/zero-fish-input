package dev.zeroinput.ime.core

import dev.zeroinput.engine.api.*
import org.junit.Assert.*
import org.junit.Test

class DictionaryCandidatePagingTest {
    @Test fun explicitNativeReadingOverridesCompactAliasesWhenPagingAndRecheckingRoutes() {
        val joined = Candidate("entry", "西安", input = "xian", dictionaryReading = "xian")
        val split = joined.copy(dictionaryReading = "xi an")
        val first = EngineSnapshot("xi'an", "xi an", listOf(joined), hasNextPage = true)
        val second = first.copy(candidates = listOf(split), hasNextPage = false, hasPreviousPage = true)
        val store = Store(PersonalSuggestionPage(dictionaryEditsApplied = true,
            suppressedDictionaryEntries = setOf("西安\txian", "西安\txi an"),
            suppressedCanonicalEntries = setOf("西安\txi an")))
        val paging = PersonalCandidatePaging()
        assertEquals(1, paging.publish(first, store, InputLanguage.CHINESE, true) { it }.candidates.size)
        assertTrue(paging.publish(second, store, InputLanguage.CHINESE, true) { it }.candidates.isEmpty())
        val route = CandidateWindow.Route(0, 0, joined)
        assertFalse(route.matches(split))
        assertTrue(route.matches(joined.copy(comment = "new display note")))
    }

    @Test fun queryFailureHidesChineseRowsUntilTheFiltersAreAvailableAgain() {
        val paging = PersonalCandidatePaging()
        val store = Store(PersonalSuggestionPage(suppressedDictionaryTexts = setOf("你好"), dictionaryEditsApplied = true))
        fun publish() = paging.publish(native, store, InputLanguage.CHINESE, true) { it }
        val before = publish()
        store.fail = true
        assertTrue(publish().candidates.isEmpty())
        assertTrue(paging.editsPending)
        store.fail = false
        assertEquals(before, publish())
        assertFalse(paging.editsPending)
    }

    @Test fun failedEnglishQueryKeepsPublicCompletionsAvailable() {
        val paging = PersonalCandidatePaging()
        val store = Store(PersonalSuggestionPage()).apply { fail = true }
        val english = EngineSnapshot("hel", "hel", listOf(Candidate("word", "hello")))
        assertEquals(english, paging.publish(english, store, InputLanguage.ENGLISH, true) { it })
        assertFalse(paging.editsPending)
    }

    @Test fun unverifiedFiltersDiscardSavedPagesEvenIfTheNextQueryUsesTheSameRevision() {
        val paging = PersonalCandidatePaging()
        val store = Store(PersonalSuggestionPage(listOf(PersonalSuggestion("old", "您好", 8)), hasMore = true))
        fun publish() = paging.publish(native, store, InputLanguage.CHINESE, true) { it }
        assertTrue(publish().hasNextPage)
        store.page = PersonalSuggestionPage(ready = false, editsUnproven = true)
        assertTrue(publish().candidates.isEmpty())
        store.page = PersonalSuggestionPage(ready = false, dictionaryEditsApplied = true,
            suppressedDictionaryTexts = setOf("你好"))
        val restored = publish()
        assertEquals(listOf("other"), restored.candidates.map { it.id })
        assertFalse(restored.hasNextPage)
    }

    @Test fun revocationDuringNormalizationDiscardsTheEntireMergedPage() {
        val paging = PersonalCandidatePaging()
        val store = Store(PersonalSuggestionPage(listOf(PersonalSuggestion("old", "您好", 8))))
        val revoked = paging.publish(native, store, InputLanguage.CHINESE, true) {
            store.valid = false
            it
        }
        assertTrue(revoked.candidates.isEmpty())
        assertTrue(paging.editsPending)
        assertFalse(paging.hasPersonalPriority)
        store.valid = true
        store.page = PersonalSuggestionPage(revision = 1)
        assertEquals(native, paging.publish(native, store, InputLanguage.CHINESE, true) { it })
    }

    @Test fun pendingAnswersKeepFilteredNativeRowsAndTheLastResolvedPersonalPage() {
        val paging = PersonalCandidatePaging()
        val store = Store(PersonalSuggestionPage(listOf(PersonalSuggestion("replacement", "您好", 100)),
            hasMore = true, dictionaryEditsApplied = true, suppressedDictionaryTexts = setOf("你好")))
        val first = paging.publish(native, store, InputLanguage.CHINESE, true) { it }
        assertTrue(paging.changePage(PageDirection.NEXT, native))
        store.page = PersonalSuggestionPage(ready = false, dictionaryEditsApplied = true,
            suppressedDictionaryTexts = setOf("你好"))
        val pending = paging.publish(native, store, InputLanguage.CHINESE, true) { it }
        assertEquals(first, pending)
        assertFalse(paging.editsPending)
        assertEquals(listOf("personal:replacement", "other"), pending.candidates.map { it.id })
    }

    @Test fun wholeInputSuggestionsCannotReplaceAFixedSegment() {
        val native = EngineSnapshot("nihao", "你 hao", listOf(Candidate("keep", "好", input = "hao"),
            Candidate("hide", "号", input = "hao")), canUndoSelection = true)
        val store = Store(PersonalSuggestionPage(
            items = listOf(PersonalSuggestion("whole", "拟好", 100, "nihao")),
            hasMore = true,
            suppressedDictionaryEntries = setOf("号\thao"),
            dictionaryEditsApplied = true,
        ))
        val paging = PersonalCandidatePaging()
        val fixed = paging.publish(native, store, InputLanguage.CHINESE, true) { it }
        assertEquals(listOf("keep"), fixed.candidates.map { it.id })
        assertFalse(fixed.hasNextPage)
        val reset = paging.publish(native.copy(canUndoSelection = false), store, InputLanguage.CHINESE, true) { it }
        assertEquals("personal:whole", reset.candidates.first().id)
    }

    private val native = EngineSnapshot("nihao", "ni hao", listOf(Candidate("original", "你好"), Candidate("other", "拟好")))
    @Test fun explicitSyllableBreaksDistinguishNativeReadings() {
        val store = Store(PersonalSuggestionPage(dictionaryEditsApplied = true,
            suppressedDictionaryEntries = setOf("西安\txian")))
        val snapshot = EngineSnapshot("xi'an", "xi an", listOf(
            Candidate("joined", "西安", input = "xian"), Candidate("split", "西安", input = "xi an")))
        val page = PersonalCandidatePaging().publish(snapshot, store, InputLanguage.CHINESE, true) { it }
        assertEquals(listOf("split"), page.candidates.map { it.id })
    }

    @Test fun canonicalCandidateReadingsFilterTyposWithoutHidingAnotherPronunciation() {
        val paging = PersonalCandidatePaging()
        val store = Store(PersonalSuggestionPage(dictionaryEditsApplied = true,
            suppressedDictionaryEntries = setOf("你好\tnihao")))
        val snapshot = EngineSnapshot("nihoa", "nihoa", listOf(
            Candidate("corrected", "你好", input = "nihao"), Candidate("other_reading", "你好", input = "niha")))
        assertEquals(listOf("other_reading"), paging.publish(snapshot, store, InputLanguage.CHINESE, true) { it }.candidates.map { it.id })
    }
    @Test fun hiddenOriginalDoesNotReturnWhenEveryNativeCandidateIsFiltered() {
        val paging = PersonalCandidatePaging()
        val store = Store(PersonalSuggestionPage(suppressedDictionaryTexts = setOf("你好", "拟好"), dictionaryEditsApplied = true))
        assertTrue(paging.publish(native, store, InputLanguage.CHINESE, true) { it }.candidates.isEmpty())
        assertTrue(paging.editsApplied)
    }
    @Test fun replacementsTakeTheDefaultSelectionAndNativeRoutesKeepTheirIdentity() {
        val paging = PersonalCandidatePaging()
        val store = Store(PersonalSuggestionPage(listOf(PersonalSuggestion("replacement", "您好", 100)),
            suppressedDictionaryTexts = setOf("你好"), dictionaryEditsApplied = true))
        val result = paging.publish(native, store, InputLanguage.CHINESE, true) { it }
        assertEquals(listOf("personal:replacement", "other"), result.candidates.map { it.id })
        assertEquals(0, result.highlightedIndex)
    }
    @Test fun privateEditorsNeverQueryTheEditStoreAndPendingEditsCannotExposeOriginals() {
        val paging = PersonalCandidatePaging()
        val store = Store(PersonalSuggestionPage(ready = false, dictionaryEditsApplied = true, editsUnproven = true))
        assertTrue(paging.publish(native, store, InputLanguage.CHINESE, true) { it }.candidates.isEmpty())
        assertTrue(paging.editsPending)
        val calls = store.calls
        assertEquals(native, paging.publish(native, store, InputLanguage.CHINESE, false) { it })
        assertEquals(calls, store.calls)
        assertFalse(paging.editsApplied)
    }
    private class Store(var page: PersonalSuggestionPage) : PagedPersonalizationStore {
        var calls = 0
        var fail = false
        var valid = true
        override fun canSelectSuggestion(revision: Long) = valid
        override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int): PersonalSuggestionPage {
            calls++
            check(!fail)
            return page
        }
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = page.items
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }
}
