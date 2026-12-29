package dev.zeroinput.engine.rime

import dev.zeroinput.engine.api.PersonalSuggestionPage
import org.junit.Assert.*
import org.junit.Test

class RimeDictionaryReadingTest {
    @Test fun firstAndBrowsedCandidatesKeepSyllableBoundariesSeparateFromCompactSpelling() {
        val joined = PersonalSuggestionPage(suppressedDictionaryEntries = setOf("西安\txian"))
        val split = PersonalSuggestionPage(suppressedDictionaryEntries = setOf("西安\txian", "西安\txi an"),
            suppressedCanonicalEntries = setOf("西安\txi an"))
        for (comment in listOf("xi an", "xi'an", " xi  an ", "xian")) {
            val first = NativeRimeUpdate("xian", "xi an", "", arrayOf("西安"), arrayOf(comment),
                0, false, 0, 4, arrayOf("xi an"), intArrayOf(0, 4))
            val next = NativeCandidatePage(first.candidates, first.comments, false)
            val firstCandidate = RimeInputEngine.candidates(first, fullPinyin = true).single()
            val nextCandidate = RimeInputEngine.candidates(next).single()
            assertNotNull(firstCandidate.pinyinMatch)
            assertNull(nextCandidate.pinyinMatch)
            for (candidate in listOf(firstCandidate, nextCandidate)) {
                assertTrue(candidate.input == "xian")
                assertTrue(candidate.comment == comment)
                assertEquals(comment == "xian", joined.suppresses(candidate))
                assertEquals(comment != "xian", split.suppresses(candidate))
            }
        }
    }

    @Test fun missingOrUnsupportedReadingsRetainTheTextOnlyFallback() {
        val page = PersonalSuggestionPage(suppressedDictionaryTexts = setOf("西安"))
        for (comment in listOf("", "  '", "xi3 an", "a".repeat(129))) {
            val pageData = NativeCandidatePage(arrayOf("西安"), arrayOf(comment), false)
            val candidate = RimeInputEngine.candidates(pageData).single()
            assertNull(candidate.dictionaryReading)
            assertTrue(candidate.input.isEmpty())
            assertTrue(page.suppresses(candidate))
        }
    }
}
