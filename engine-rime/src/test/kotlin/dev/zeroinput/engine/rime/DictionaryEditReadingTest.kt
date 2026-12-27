package dev.zeroinput.engine.rime

import dev.zeroinput.engine.api.*
import org.junit.Assert.*
import org.junit.Test

class DictionaryEditReadingTest {
    @Test fun exactMatchesRequireEverySyllableOfTheActiveScheme() {
        val nine = ChineseInputOptions(keyboardLayout = ChineseKeyboardLayout.NINE_KEY)
        for (code in listOf("64426", "ni'426", "64'hao", "64'426", "ni hao")) {
            assertEquals(DictionaryEditReading.Match.EXACT, DictionaryEditReading.match("ni hao", code, nine))
        }
        for (code in listOf("64", "6442", "n'426", "ni'h")) {
            assertEquals(DictionaryEditReading.Match.PARTIAL, DictionaryEditReading.match("ni hao", code, nine))
        }
        assertEquals(DictionaryEditReading.Match.NONE, DictionaryEditReading.match("ni hao", "6'4426", nine.copy(abbreviatedPinyin = false)))
        val fuzzy = ChineseInputOptions().withFuzzy(FuzzyPinyinPair.N_L, true)
        assertEquals(DictionaryEditReading.Match.PARTIAL, DictionaryEditReading.match("ni hao", "lihao", fuzzy))
        for ((scheme, code) in listOf(DoublePinyinScheme.MICROSOFT to "m;", DoublePinyinScheme.ZIRANMA to "my")) {
            val options = ChineseInputOptions(doublePinyinScheme = scheme)
            assertEquals(DictionaryEditReading.Match.EXACT, DictionaryEditReading.match("ming", code, options))
            assertEquals(DictionaryEditReading.Match.PARTIAL, DictionaryEditReading.match("ming tian", code, options))
        }
    }

    @Test fun spellingSupportsFullMixedAbbreviationsAndExplicitBoundaries() {
        for (code in listOf("nihao", "ni'hao", "nh", "nhao", "nih", "zhg")) {
            assertTrue(code, DictionaryEditReading.matches(if (code == "zhg") "zhong guo" else "ni hao", code, ChineseInputOptions()))
        }
        assertFalse(DictionaryEditReading.matches("ni hao", "nhao", ChineseInputOptions(abbreviatedPinyin = false)))
        assertFalse(DictionaryEditReading.matches("ni hao", "nihk", ChineseInputOptions()))
        assertFalse(DictionaryEditReading.matches("chi", "c'h", ChineseInputOptions()))
        assertTrue(DictionaryEditReading.matches("ci hui", "c'h", ChineseInputOptions()))
    }
    @Test fun nineKeyRespectsSelectedSyllablesAndDoublePinyinUsesConfiguredScheme() {
        for (code in listOf("64426", "ni'426", "64'hao")) assertTrue(DictionaryEditReading.matches("ni hao", code,
            ChineseInputOptions(keyboardLayout = ChineseKeyboardLayout.NINE_KEY)))
        for (scheme in listOf(DoublePinyinScheme.MICROSOFT, DoublePinyinScheme.ZIRANMA)) {
            assertTrue(DictionaryEditReading.matches("ni hao", "nihk", ChineseInputOptions(doublePinyinScheme = scheme)))
        }
    }
    @Test fun fuzzyMatchingFollowsEnabledPairs() {
        assertFalse(DictionaryEditReading.matches("ni hao", "lihao", ChineseInputOptions()))
        assertTrue(DictionaryEditReading.matches("ni hao", "lihao", ChineseInputOptions().withFuzzy(FuzzyPinyinPair.N_L, true)))
        assertFalse(DictionaryEditReading.matches("", "n", ChineseInputOptions()))
    }
}
