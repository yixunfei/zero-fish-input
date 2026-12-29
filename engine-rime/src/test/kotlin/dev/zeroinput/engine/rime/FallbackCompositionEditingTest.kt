package dev.zeroinput.engine.rime

import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.FuzzyPinyinPair
import org.junit.Assert.*
import org.junit.Test

class FallbackCompositionEditingTest {
    @Test fun phraseSelectionUsesAlignedCharactersAndKeepsTheSecondReadingAvailable() {
        val engine = FallbackPinyinEngine()
        for ((raw, phrase, suffix) in listOf(
            Triple("ningmeng", "柠檬", "meng"),
            Triple("''ning''meng'", "柠檬", "meng'"),
            Triple("zhongguo", "中国", "guo"),
            Triple("shijie", "世界", "jie"),
        )) {
            assertEquals(phrase, engine.restoreComposition(raw).snapshot.candidates.first().text)
            assertEquals(phrase.take(1), engine.selectSyllable().snapshot.candidates.first().text)
            val first = engine.selectCandidate(0)
            assertEquals(phrase.take(1) + suffix, first.snapshot.composition)
            assertEquals(phrase.takeLast(1), first.snapshot.candidates.first().text)
            assertEquals(raw, engine.undoSelection().snapshot.composition)
            engine.selectSyllable()
            engine.selectCandidate(0)
            val commit = engine.selectCandidate(0)
            assertEquals(phrase, commit.committedText)
            assertEquals(raw.replace("'", ""), commit.learningInput)
        }
    }

    @Test fun unusableSuffixDoesNotReplaceTheExistingCompositionWithAShorterSplit() {
        val engine = FallbackPinyinEngine()
        val before = engine.restoreComposition("nixyz").snapshot
        val split = engine.selectSyllable()
        assertFalse(split.consumed)
        assertEquals(before, split.snapshot)
        assertEquals("nixyz", engine.handle(EngineKey.Enter).committedText)
    }

    @Test fun phraseSplitConsumesPhysicalKeysButLearnsTheFullReading() {
        for ((options, raw, suffix) in listOf(
            Triple(ChineseInputOptions(), "nmeng", "meng"),
            Triple(ChineseInputOptions().withFuzzy(FuzzyPinyinPair.N_L, true), "lingmeng", "meng"),
            Triple(ChineseInputOptions(doublePinyinScheme = DoublePinyinScheme.MICROSOFT), "n;mg", "mg"),
            Triple(ChineseInputOptions(keyboardLayout = ChineseKeyboardLayout.NINE_KEY), "64646364", "6364"),
        )) {
            val engine = FallbackPinyinEngine(options)
            engine.restoreComposition(raw)
            assertEquals("柠", engine.selectSyllable().snapshot.candidates.first().text)
            assertEquals("柠" + suffix, engine.selectCandidate(0).snapshot.composition)
            assertEquals("檬", engine.selectSyllable().snapshot.candidates.first().text)
            val commit = engine.selectCandidate(0)
            assertEquals("柠檬", commit.committedText)
            assertEquals("ningmeng", commit.learningInput)
        }
    }

    @Test fun extendingTheRemainingKeysRetiresTheAlignedCharacterUntilUndo() {
        val engine = FallbackPinyinEngine()
        engine.restoreComposition("ningmeng")
        engine.selectSyllable()
        engine.selectCandidate(0)
        val extended = engine.handle(EngineKey.Character("x")).snapshot
        assertEquals("柠mengx", extended.composition)
        assertTrue(extended.candidates.none { it.text == "檬" })
        assertEquals("檬", engine.handle(EngineKey.Backspace).snapshot.candidates.first().text)
        assertEquals("ningmeng", engine.handle(EngineKey.Backspace).snapshot.composition)
    }

    @Test fun syllableSelectionConsumesTheExplicitReadingAndSeparatorTogether() {
        for ((code, first) in listOf("ai'ni" to "爱", "''ai''ni" to "爱", "a'ni" to "啊", "c'ni" to "吃")) {
            val engine = FallbackPinyinEngine()
            engine.restoreComposition(code)
            val candidates = engine.selectSyllable().snapshot.candidates
            assertEquals(first, candidates.first().text)
            assertEquals(first + "ni", engine.selectCandidate(0).snapshot.composition)
            assertEquals(code, engine.undoSelection().snapshot.composition)
            engine.selectSyllable()
            engine.selectCandidate(0)
            assertEquals(first + "你", engine.selectCandidate(0).committedText)
        }
    }

    @Test fun unseparatedSyllablePrefersTheLongestReadingThatLeavesAUsableSuffix() {
        for ((code, remaining) in listOf("aini" to "爱ni", "ani" to "啊ni", "jiani" to "家ni", "jianhao" to "见hao")) {
            val engine = FallbackPinyinEngine()
            engine.restoreComposition(code)
            engine.selectSyllable()
            assertEquals(remaining, engine.selectCandidate(0).snapshot.composition)
        }
    }

    @Test fun eachSelectionKeepsItsOwnBackspaceBoundary() {
        val engine = FallbackPinyinEngine()
        fun choose(text: String) {
            engine.selectSyllable()
            val index = engine.snapshot.candidates.indexOfFirst { it.text == text }
            assertTrue(index >= 0)
            assertTrue(engine.selectCandidate(index).committedText.isEmpty())
        }
        engine.restoreComposition("nihao")
        choose("你")
        "ma".forEach { engine.handle(EngineKey.Character(it.toString())) }
        choose("好")
        assertEquals("你好ma", engine.snapshot.composition)
        for (expected in listOf("你haoma", "你haom", "你hao", "nihao")) {
            val update = engine.handle(EngineKey.Backspace)
            assertTrue(update.consumed)
            assertTrue(update.committedText.isEmpty())
            assertEquals(expected, update.snapshot.composition)
        }
        assertFalse(engine.snapshot.canUndoSelection)
    }

    @Test fun deletingNewInputAfterSegmentSelectionPreservesTheSelectedSegment() {
        val engine = FallbackPinyinEngine()
        engine.restoreComposition("nihao")
        engine.selectSyllable()
        engine.selectCandidate(engine.snapshot.candidates.indexOfFirst { it.text == "你" })
        engine.handle(EngineKey.Character("x"))
        val update = engine.handle(EngineKey.Backspace)
        assertEquals("nihao", update.snapshot.rawInput)
        assertTrue(update.snapshot.composition.startsWith("你"))
        assertTrue(update.snapshot.canUndoSelection)
        assertTrue(update.committedText.isEmpty())
        assertFalse(engine.handle(EngineKey.Backspace).snapshot.canUndoSelection)
    }
}
