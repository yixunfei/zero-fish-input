package dev.zeroinput.engine.rime

import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.CompositionSelection
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.FuzzyPinyinPair
import dev.zeroinput.engine.api.InputLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackPinyinEngineTest {
    @Test fun punctuationConfirmsOnlyTheVisibleChoiceAndPreservesAnyUnmatchedSuffix() {
        val engine = FallbackPinyinEngine(ChineseInputOptions(candidatePageSize = 5))
        engine.restoreComposition("ni")
        val first = engine.handle(EngineKey.Character(","))
        assertEquals("你,", first.committedText)
        assertEquals("你", first.learningText)
        assertEquals("ni", first.learningInput)
        engine.restoreComposition("ni")
        assertTrue(engine.changePage(dev.zeroinput.engine.api.PageDirection.NEXT).consumed)
        val visible = engine.snapshot.candidates[engine.snapshot.highlightedIndex]
        assertEquals(visible.text + ".", engine.handle(EngineKey.Character(".")).committedText)
        engine.restoreComposition("ni'ai")
        engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "你" })
        assertEquals("你爱。", engine.handle(EngineKey.Character("。")).committedText)
        engine.restoreComposition("ni'qqq")
        val partial = engine.handle(EngineKey.Character(","))
        assertEquals("你qqq,", partial.committedText)
        assertFalse(partial.learnable)
        assertTrue(engine.restoreComposition("qqq").snapshot.candidates.isEmpty())
        assertEquals("qqq,", engine.handle(EngineKey.Character(",")).committedText)
    }

    @Test fun continuationMatchesTheActiveLayoutAndTheActualCharacterRoute() {
        val layouts = listOf(
            ChineseInputOptions() to "aZ'",
            ChineseInputOptions(doublePinyinScheme = DoublePinyinScheme.MICROSOFT) to "aZ';",
            ChineseInputOptions(keyboardLayout = ChineseKeyboardLayout.NINE_KEY) to "aZ'29",
        )
        for ((options, accepted) in layouts) {
            val engine = FallbackPinyinEngine(options)
            assertFalse(engine.acceptsCompositionCharacter(';'))
            assertEquals(";", engine.handle(EngineKey.Character(";")).committedText)
            for (ch in "aZ';0129é中９") {
                val before = engine.restoreComposition("ni").snapshot
                assertEquals(ch in accepted, engine.acceptsCompositionCharacter(ch))
                val update = engine.handle(EngineKey.Character(ch.toString()))
                assertEquals(if (ch in accepted) "ni${ch.lowercaseChar()}" else "", update.snapshot.rawInput)
                val prefix = if (ch == ';') before.candidates.firstOrNull()?.text ?: "ni" else "ni"
                assertEquals(if (ch in accepted) "" else "$prefix$ch", update.committedText)
            }
        }
    }

    @Test fun fullPinyinCannotTreatDigitsAsSpellingAtAnInteriorCaret() {
        val engine = FallbackPinyinEngine()
        engine.restoreComposition("ni")
        engine.selectComposition(CompositionSelection(1))
        assertFalse(engine.acceptsCompositionCharacter('4'))
        assertEquals("ni4", engine.handle(EngineKey.Character("4")).committedText)
    }

    @Test fun `full and double pinyin commit digits without converting them to letters`() {
        for (scheme in dev.zeroinput.engine.api.DoublePinyinScheme.entries) {
            val engine = FallbackPinyinEngine(ChineseInputOptions(doublePinyinScheme = scheme))
            for (digit in '2'..'9') {
                val update = engine.handle(EngineKey.Character(digit.toString()))
                assertEquals(digit.toString(), update.committedText)
                assertFalse(update.snapshot.isComposing)
            }
        }
    }

    @Test fun `mixed nasal recovery offers the corrected phrase after the literal mixed spelling`() {
        val engine = FallbackPinyinEngine()
        val snapshot = engine.restoreComposition("nmeng").snapshot
        assertEquals("nmeng", snapshot.rawInput)
        assertEquals(listOf("柠檬", "你们"), snapshot.candidates.take(2).map { it.text })
        assertEquals("你们", engine.selectCandidate(1).committedText)
        val disabled = FallbackPinyinEngine(ChineseInputOptions(abbreviatedPinyin = false))
        assertTrue(disabled.restoreComposition("nmeng").snapshot.candidates.none { it.text == "你们" })
    }

    @Test fun `known phrases accept abbreviated and mixed input while native pinyin warms up`() {
        val engine = FallbackPinyinEngine()
        for (code in listOf("zg", "zhg", "zhongg", "zguo")) {
            engine.restoreComposition(code)
            assertEquals("中国", engine.handle(EngineKey.Space).committedText)
        }
        val disabled = FallbackPinyinEngine(ChineseInputOptions(abbreviatedPinyin = false))
        assertTrue(disabled.restoreComposition("zg").snapshot.candidates.none { it.text == "中国" })
        for (initial in listOf("p", "q")) {
            assertTrue(engine.restoreComposition(initial).snapshot.candidates.isNotEmpty())
        }
    }

    @Test fun `nine key handoff preserves digits and converts using public readings`() {
        val engine = FallbackPinyinEngine(ChineseInputOptions(
            keyboardLayout = dev.zeroinput.engine.api.ChineseKeyboardLayout.NINE_KEY))
        "64".forEach { engine.handle(EngineKey.Character(it.toString())) }
        assertEquals("64", engine.snapshot.rawInput)
        assertTrue(engine.snapshot.candidates.any { it.text == "你" })
        val update = engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "你" })
        assertEquals("你", update.committedText)
        assertEquals("ni", update.committedInput)
        engine.restoreComposition("64")
        assertTrue(engine.snapshot.candidates.any { it.text == "你" })
    }

    @Test fun explicitSeparatorUsesTwoReadingsAndKeepsTheSecondInitialAfterSelection() {
        val engine = FallbackPinyinEngine()
        for (letter in "c'h") engine.handle(EngineKey.Character(letter.toString()))
        val index = engine.snapshot.candidates.indexOfFirst { it.text == "吃" }
        assertTrue(index >= 0)
        val first = engine.selectCandidate(index)
        assertTrue(first.committedText.isEmpty())
        assertEquals("吃h", first.snapshot.composition)
        val second = first.snapshot.candidates.indexOfFirst { it.text == "好" }
        assertEquals("吃好", engine.selectCandidate(second).committedText)
        assertTrue(engine.restoreComposition("n'ihao").snapshot.candidates.none { it.text == "你好" })
        assertTrue(engine.restoreComposition("ni'hao").snapshot.candidates.any { it.text == "你好" })
    }

    @Test fun `leading separators are consumed by whole phrase completions`() {
        for (raw in listOf("'nih", "''ni'h", "'nihao'")) {
            val engine = FallbackPinyinEngine()
            engine.restoreComposition(raw)
            val update = engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "你好" })
            assertEquals(raw, "你好", update.committedText)
            assertEquals("nihao", update.committedInput)
            assertFalse(update.snapshot.isComposing)
        }
    }

    @Test fun `segment selection followed by completion consumes separators exactly once`() {
        val engine = FallbackPinyinEngine()
        engine.restoreComposition("''ni''ai'")
        engine.selectSyllable()
        engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "你" })
        assertEquals("你ai'", engine.snapshot.composition)
        engine.undoSelection()
        assertEquals("''ni''ai'", engine.snapshot.composition)
        engine.selectSyllable()
        engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "你" })
        val update = engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "爱" })
        assertEquals("你爱", update.committedText)
        assertEquals("niai", update.committedInput)
        assertFalse(update.snapshot.isComposing)
    }

    @Test
    fun `extended fuzzy pairs remain available on the immediate engine`() {
        val options = ChineseInputOptions()
            .withFuzzy(FuzzyPinyinPair.N_L, true)
            .withFuzzy(FuzzyPinyinPair.ON_ONG, true)
        val engine = FallbackPinyinEngine(options)

        engine.restoreComposition("li")
        assertTrue(engine.snapshot.candidates.any { it.text == "你" })
        engine.restoreComposition("gon")
        assertTrue(engine.snapshot.candidates.any { it.text == "公" })
    }

    @Test
    fun `shared initial fuzzy pairs preserve canonical h syllables`() {
        val options = ChineseInputOptions().withFuzzy(FuzzyPinyinPair.Z_ZH, true)
        val variants = FuzzyPinyinMatcher.variants("zhe", options, setOf("zhe"))

        assertTrue("zhe" in variants)
        assertTrue("ze" in variants)
        assertFalse("zhhe" in variants)
    }

    @Test fun `input beyond the composition bound is returned to the controller without silent consumption`() {
        val engine = FallbackPinyinEngine()
        engine.restoreComposition("a".repeat(128))
        val update = engine.handle(EngineKey.Character("b"))
        assertFalse(update.consumed)
        assertEquals(128, update.snapshot.rawInput.length)
    }

    @Test fun `paging reaches every prefix result and stops without repeats`() {
        val engine = FallbackPinyinEngine()
        engine.restoreComposition("z")
        val seen = mutableSetOf<String>()
        var pages = 0
        do {
            for (candidate in engine.snapshot.candidates) assertTrue(seen.add(candidate.text))
            pages++
        } while (engine.changePage(dev.zeroinput.engine.api.PageDirection.NEXT).consumed)
        assertTrue(pages > 1)
        assertTrue(seen.size > 8)
        assertFalse(engine.snapshot.hasNextPage)
    }

    @Test fun `complete syllables do not repeat candidates from shorter completion prefixes`() {
        val engine = FallbackPinyinEngine(ChineseInputOptions(candidatePageSize = 5))
        engine.restoreComposition("ni")
        val seen = mutableSetOf<String>()
        do {
            for (candidate in engine.snapshot.candidates) assertTrue(seen.add(candidate.text))
        } while (engine.changePage(dev.zeroinput.engine.api.PageDirection.NEXT).consumed)
        assertEquals(setOf("你", "呢", "尼", "你好", "你们", "柠檬"), seen)
    }

    @Test fun `partial selection only consumes a complete reading before unmatched input`() {
        val engine = FallbackPinyinEngine()
        engine.restoreComposition("nix")
        assertEquals(listOf("你", "呢", "尼"), engine.snapshot.candidates.map { it.text })
        val update = engine.selectCandidate(0)
        assertEquals("你x", update.snapshot.composition)
        assertTrue(update.committedText.isEmpty())
        assertTrue(update.committedInput.isEmpty())
    }

    @Test fun `fuzzy segment selections learn canonical readings and preserve remaining input`() {
        val options = ChineseInputOptions()
            .withFuzzy(FuzzyPinyinPair.N_L, true)
            .withFuzzy(FuzzyPinyinPair.ON_ONG, true)
        val engine = FallbackPinyinEngine(options)
        engine.restoreComposition("li'ai'gon")
        engine.selectSyllable()
        engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "你" })
        assertEquals("你ai'gon", engine.snapshot.composition)
        engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "爱" })
        val update = engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "公" })
        assertEquals("你爱公", update.committedText)
        assertEquals("niaigong", update.committedInput)
        assertTrue(update.learnable)
        assertFalse(update.snapshot.isComposing)
    }

    @Test fun `unknown phrase supports segment undo and complete canonical learning`() {
        val engine = FallbackPinyinEngine()
        engine.restoreComposition("ni'ai'hao")
        engine.selectSyllable()
        engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "你" })
        assertEquals("你ai'hao", engine.snapshot.composition)
        assertTrue(engine.snapshot.canUndoSelection)
        engine.undoSelection()
        assertEquals("ni'ai'hao", engine.snapshot.composition)
        engine.selectSyllable()
        engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "你" })
        engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "爱" })
        val update = engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "浩" })
        assertEquals("你爱浩", update.committedText)
        assertEquals("niaihao", update.committedInput)
        assertTrue(update.learnable)
        assertFalse(update.snapshot.isComposing)
    }

    private val context = EditorContext(
        language = InputLanguage.CHINESE,
        isSensitive = false,
        learningAllowed = true,
        packageName = "test",
    )

    @Test
    fun `enter commits raw input without choosing a candidate or learning`() {
        val engine = FallbackPinyinEngine()
        engine.start(context)
        "nihao".forEach { engine.handle(EngineKey.Character(it.toString())) }

        val update = engine.handle(EngineKey.Enter)

        assertTrue(update.consumed)
        assertEquals("nihao", update.committedText)
        assertFalse(update.learnable)
        assertFalse(update.snapshot.isComposing)
        assertFalse(engine.handle(EngineKey.Enter).consumed)
    }

    @Test
    fun `enter commits unknown composition without newline`() {
        val engine = FallbackPinyinEngine()
        engine.start(context)
        "qz".forEach { engine.handle(EngineKey.Character(it.toString())) }

        val update = engine.handle(EngineKey.Enter)

        assertTrue(update.consumed)
        assertEquals("qz", update.committedText)
        assertFalse(update.snapshot.isComposing)
    }

    @Test
    fun `uppercase pinyin remains composing in Chinese mode`() {
        val engine = FallbackPinyinEngine()
        engine.start(context)

        "NI".forEach { engine.handle(EngineKey.Character(it.toString())) }

        assertEquals("ni", engine.snapshot.rawInput)
        assertTrue(engine.snapshot.isComposing)
        assertEquals("你", engine.handle(EngineKey.Space).committedText)
    }

    @Test
    fun `space confirms composition and only inserts whitespace when idle`() {
        val engine = FallbackPinyinEngine()
        engine.start(context)
        "nihao".forEach { engine.handle(EngineKey.Character(it.toString())) }

        val update = engine.handle(EngineKey.Space)

        assertEquals("你好", update.committedText)
        assertFalse(update.snapshot.isComposing)
        assertEquals(" ", engine.handle(EngineKey.Space).committedText)
    }
}
