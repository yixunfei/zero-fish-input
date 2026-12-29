package dev.zeroinput.engine.rime

import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseScript
import dev.zeroinput.engine.api.FuzzyPinyinPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinyinAlgebraTest {
    @Test
    fun `default enables abbreviations without widening exact syllables`() {
        val rules = PinyinAlgebra.rules(ChineseInputOptions())
        assertTrue(rules.isNotEmpty())
        assertTrue(rules.all { it.startsWith("abbrev/") })
    }

    @Test
    fun `each fuzzy pair is independently reversible`() {
        val initial = ChineseInputOptions(abbreviatedPinyin = false)
        for (pair in FuzzyPinyinPair.entries) {
            val enabled = initial.withFuzzy(pair, true)
            assertEquals(2, PinyinAlgebra.rules(enabled).size)
            assertTrue(enabled.isFuzzyEnabled(pair))
            assertFalse(initial.isFuzzyEnabled(pair))
            assertEquals(initial.withAllFuzzy(false), enabled.withFuzzy(pair, false))
            assertNotEquals(PinyinAlgebra.schemaId(initial), PinyinAlgebra.schemaId(enabled))
        }
    }

    @Test
    fun `display switches do not rebuild the syllable index`() {
        val initial = ChineseInputOptions()
        val switched = initial.copy(script = ChineseScript.TRADITIONAL, chinesePunctuation = false)
        assertEquals(PinyinAlgebra.schemaId(initial), PinyinAlgebra.schemaId(switched))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unknown fuzzy bits fail closed`() {
        ChineseInputOptions(fuzzyPinyinMask = ChineseInputOptions.MAX_FUZZY_PINYIN_MASK + 1)
    }

    @Test
    fun `extended initial and nasal pairs compile reversible rules`() {
        val options = ChineseInputOptions(abbreviatedPinyin = false)
            .withFuzzy(FuzzyPinyinPair.R_L, true)
            .withFuzzy(FuzzyPinyinPair.H_F, true)
            .withFuzzy(FuzzyPinyinPair.IAN_IANG, true)
            .withFuzzy(FuzzyPinyinPair.UAN_UANG, true)
            .withFuzzy(FuzzyPinyinPair.ON_ONG, true)
        val rules = PinyinAlgebra.rules(options)
        assertTrue(rules.contains("fuzz/^r/l/"))
        assertTrue(rules.contains("fuzz/^h/f/"))
        assertTrue("jiang" in derivedSpellings("jian", rules))
        assertTrue("guang" in derivedSpellings("guan", rules))
        assertTrue("gong" in derivedSpellings("gon", rules))
    }

    @Test fun nasalFinalsRequireTheEntireFinalInBothDirectionsAndEngines() {
        val samples = listOf(
            Triple(FuzzyPinyinPair.AN_ANG, "an", "ang"),
            Triple(FuzzyPinyinPair.AN_ANG, "ban", "bang"),
            Triple(FuzzyPinyinPair.AN_ANG, "zhan", "zhang"),
            Triple(FuzzyPinyinPair.IAN_IANG, "jian", "jiang"),
            Triple(FuzzyPinyinPair.UAN_UANG, "guan", "guang"),
            Triple(FuzzyPinyinPair.UAN_UANG, "zhuan", "zhuang"),
            Triple(FuzzyPinyinPair.EN_ENG, "shen", "sheng"),
            Triple(FuzzyPinyinPair.IN_ING, "jin", "jing"),
            Triple(FuzzyPinyinPair.ON_ONG, "zhon", "zhong"),
        )
        val pairs = samples.map { it.first }.distinct()
        for (mask in 0 until (1 shl pairs.size)) {
            var options = ChineseInputOptions(abbreviatedPinyin = false)
            pairs.forEachIndexed { i, pair -> options = options.withFuzzy(pair, mask and (1 shl i) != 0) }
            val rules = PinyinAlgebra.rules(options)
            for ((pair, left, right) in samples) {
                for ((from, to) in listOf(left to right, right to left)) {
                    val expected = if (options.isFuzzyEnabled(pair)) listOf(from, to) else listOf(from)
                    assertEquals(expected, FuzzyPinyinMatcher.variants(from, options))
                    assertEquals(expected, derivedSpellings(from, rules))
                }
            }
            assertEquals(listOf("xiong"), derivedSpellings("xiong", rules))
            assertEquals(listOf("xiong"), FuzzyPinyinMatcher.variants("xiong", options))
        }
    }

    private fun derivedSpellings(value: String, rules: List<String>): List<String> =
        (listOf(value) + rules.map { rule ->
            val (action, pattern, replacement) = rule.split('/')
            assertEquals("fuzz", action)
            value.replace(Regex(pattern), replacement)
        }).distinct()

    @Test
    fun `shared sibilant initials keep the h boundary when deriving longer spellings`() {
        val options = ChineseInputOptions(abbreviatedPinyin = false)
            .withFuzzy(FuzzyPinyinPair.Z_ZH, true)
            .withFuzzy(FuzzyPinyinPair.C_CH, true)
            .withFuzzy(FuzzyPinyinPair.S_SH, true)
        val rules = PinyinAlgebra.rules(options)

        assertTrue(rules.contains("fuzz/^zh/z/"))
        assertTrue(rules.contains("fuzz/^z([^h])/zh\u00241/"))
        assertTrue(rules.contains("fuzz/^ch/c/"))
        assertTrue(rules.contains("fuzz/^c([^h])/ch\u00241/"))
        assertTrue(rules.contains("fuzz/^sh/s/"))
        assertTrue(rules.contains("fuzz/^s([^h])/sh\u00241/"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unbounded candidate pages are rejected`() {
        ChineseInputOptions(candidatePageSize = 1000)
    }
}
