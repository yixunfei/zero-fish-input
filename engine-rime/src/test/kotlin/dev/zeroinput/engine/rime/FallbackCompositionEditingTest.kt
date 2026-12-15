package dev.zeroinput.engine.rime

import dev.zeroinput.engine.api.EngineKey
import org.junit.Assert.*
import org.junit.Test

class FallbackCompositionEditingTest {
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
