package dev.zeroinput.engine.english

import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PageDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnglishInputEngineTest {
    @Test fun singleCapitalCompletesInTitleCaseUnlessCapsLockWasActive() {
        EnglishInputEngine(listOf("the")).use { engine ->
            engine.start(context)
            fun type(text: String, capsLock: Boolean = false) {
                engine.handle(EngineKey.Character(text, capsLock))
            }
            fun completion() = engine.snapshot.candidates[1].text
            type("T")
            assertEquals("The", completion())
            type("h")
            assertEquals("The", completion())
            engine.handle(EngineKey.Backspace)
            type("H")
            assertEquals("THE", completion())
            engine.handle(EngineKey.Backspace)
            assertEquals("The ", engine.selectCandidate(1).committedText)

            type("T", capsLock = true)
            assertEquals("THE", completion())
            type("h")
            assertEquals("The", completion())
            engine.handle(EngineKey.Backspace)
            assertEquals("THE ", engine.selectCandidate(1).committedText)
            type("T")
            assertEquals("The", completion())
        }
    }

    @Test fun capitalIntentSurvivesPagingButNotDeletingTheWord() {
        EnglishInputEngine(('a'..'z').map { "t$it" }).use { engine ->
            engine.start(context)
            for (locked in listOf(true, false)) {
                engine.handle(EngineKey.Character("T", capsLock = locked))
                val next = engine.changePage(PageDirection.NEXT).snapshot
                assertEquals(if (locked) "TH" else "Th", next.candidates.first().text)
                assertFalse(engine.handle(EngineKey.Backspace).snapshot.isComposing)
            }
        }
    }

    @Test fun punctuationIsCommittedButOnlyTheTypedSpellingIsLearnable() {
        EnglishInputEngine(listOf("hello")).use { engine ->
            engine.start(context)
            for (word in listOf("hello", "I'm", "can't", "Dr", "")) {
                for (suffix in listOf(".", ",", " ", "…")) {
                    word.forEach { engine.handle(EngineKey.Character(it.toString())) }
                    val update = engine.handle(if (suffix == " ") EngineKey.Space else EngineKey.Character(suffix))
                    assertEquals(word + suffix, update.committedText)
                    assertEquals(word, update.learningText)
                    assertFalse(update.snapshot.isComposing)
                }
            }
        }
    }

    @Test fun compositionClassificationMatchesEnglishEditing() {
        EnglishInputEngine(listOf("hello")).use { engine ->
            for (ch in "aZ'2é中-_") {
                engine.start(context)
                engine.handle(EngineKey.Character("h"))
                val update = engine.handle(EngineKey.Character(ch.toString()))
                val extends = ch in "aZ'"
                assertEquals(extends, engine.acceptsCompositionCharacter(ch))
                assertEquals(if (extends) "h$ch" else "", update.snapshot.composition)
                assertEquals(if (extends) "" else "h$ch", update.committedText)
            }
        }
    }

    @Test fun factoryCreationPreparesCompletionsBeforeTheFirstKey() {
        val factory = EnglishEngineFactory()
        factory.create().close()
        factory.createImmediate().use { engine ->
            engine.start(context)
            "hel".forEach { engine.handle(EngineKey.Character(it.toString())) }
            assertTrue(engine.snapshot.candidates.any { it.text == "hello" })
        }
    }

    @Test fun `non ASCII letters never enter English composition or gain a completion space`() {
        for (value in listOf("中", "é", "я")) {
            EnglishInputEngine().use { engine ->
                engine.start(context)
                val update = engine.handle(EngineKey.Character(value))
                assertFalse(update.snapshot.isComposing)
                assertTrue(update.snapshot.candidates.isEmpty())
                assertEquals(value, update.committedText)
            }
        }
    }

    @Test fun `character at the buffer limit remains available for editor fallback`() {
        val engine = EnglishInputEngine()
        engine.start(context)
        repeat(64) { engine.handle(EngineKey.Character("a")) }
        val update = engine.handle(EngineKey.Character("b"))
        assertFalse(update.consumed)
        assertEquals("a".repeat(64), update.snapshot.rawInput)
    }

    @Test fun `bundled lexicon contains a broad offline vocabulary`() {
        assertTrue(DefaultEnglishLexicon.words.size > 500)
    }

    @Test fun `enter commits the typed word without completion or newline and declines idle enter`() {
        val engine = EnglishInputEngine()
        engine.start(context)
        "hel".forEach { engine.handle(EngineKey.Character(it.toString())) }
        assertEquals("hel", engine.handle(EngineKey.Enter).committedText)
        assertFalse(engine.snapshot.isComposing)
        assertFalse(engine.handle(EngineKey.Enter).consumed)
    }

    @Test fun `disabled prediction preserves editing and learning settings keep public words`() {
        val engine = EnglishInputEngine()
        engine.start(context.copy(predictionsAllowed = false))
        "help".forEach { engine.handle(EngineKey.Character(it.toString())) }
        engine.handle(EngineKey.Backspace)
        assertEquals("hel", engine.snapshot.composition)
        assertTrue(engine.snapshot.candidates.isEmpty())
        assertFalse(engine.selectCandidate(0).consumed)
        assertEquals("hel ", engine.handle(EngineKey.Space).committedText)
        engine.start(context.copy(learningAllowed = false))
        "hel".forEach { engine.handle(EngineKey.Character(it.toString())) }
        assertTrue(engine.snapshot.candidates.any { it.text == "hello" })
        engine.close()
    }

    private val context = EditorContext(
        language = InputLanguage.ENGLISH,
        isSensitive = false,
        learningAllowed = true,
        packageName = "dev.example",
    )

    @Test
    fun `typing offers matching words and preserves composition`() {
        val engine = EnglishInputEngine()
        engine.start(context)

        "hel".forEach { engine.handle(EngineKey.Character(it.toString())) }

        assertEquals("hel", engine.snapshot.composition)
        assertTrue(engine.snapshot.candidates.any { it.text == "hello" })
    }

    @Test
    fun `space commits current word and clears composition`() {
        val engine = EnglishInputEngine()
        engine.start(context)
        "hello".forEach { engine.handle(EngineKey.Character(it.toString())) }

        val update = engine.handle(EngineKey.Space)

        assertEquals("hello ", update.committedText)
        assertFalse(update.snapshot.isComposing)
    }

    @Test
    fun `backspace with empty composition is not consumed`() {
        val engine = EnglishInputEngine()
        engine.start(context)

        assertFalse(engine.handle(EngineKey.Backspace).consumed)
    }

    @Test
    fun `duplicate public words keep their first stable occurrence`() {
        val engine = EnglishInputEngine(lexicon = listOf("hello", "HELLO", "help"))
        engine.start(context)

        "hel".forEach { engine.handle(EngineKey.Character(it.toString())) }

        assertEquals("hel", engine.snapshot.candidates.first().text)
        assertEquals(1, engine.snapshot.candidates.count { it.text.equals("hello", ignoreCase = true) && it.text.length > 3 })
    }

    @Test fun `candidate pages expose every matching word in stable order`() {
        val engine = EnglishInputEngine(lexicon = listOf("the", "there", "their", "then", "these", "they", "thing", "think", "this", "those"))
        engine.start(context)
        "th".forEach { engine.handle(EngineKey.Character(it.toString())) }
        assertEquals(8, engine.snapshot.candidates.size)
        assertTrue(engine.snapshot.hasNextPage)
        assertTrue(engine.changePage(PageDirection.NEXT).consumed)
        assertEquals(listOf("think", "this", "those"), engine.snapshot.candidates.map { it.text })
        assertTrue(engine.snapshot.hasPreviousPage)
        assertFalse(engine.changePage(PageDirection.NEXT).consumed)
        assertTrue(engine.changePage(PageDirection.PREVIOUS).consumed)
        assertEquals("th", engine.snapshot.candidates.first().text)
    }

    @Test fun `selecting a candidate commits a trailing space`() {
        val engine = EnglishInputEngine()
        engine.start(context)
        "hel".forEach { engine.handle(EngineKey.Character(it.toString())) }
        val helloIndex = engine.snapshot.candidates.indexOfFirst { it.text == "hello" }
        assertTrue(helloIndex >= 0)
        assertEquals("hello ", engine.selectCandidate(helloIndex).committedText)
    }

    @Test fun symbolCompletionPreservesCaseAndPageWithoutAddingAWordSpace() {
        EnglishInputEngine(('a'..'z').map { "an$it" }).use { engine ->
            engine.start(context)
            for (prefix in listOf("an", "An", "AN")) {
                prefix.forEach { engine.handle(EngineKey.Character(it.toString())) }
                val page = engine.changePage(PageDirection.NEXT).snapshot
                assertFalse(engine.selectCandidateBeforeSymbol(page.candidates.size).consumed)
                assertEquals(page, engine.snapshot)
                val selected = engine.selectCandidateBeforeSymbol(2)
                assertEquals(page.candidates[2].text, selected.committedText)
                assertFalse(selected.snapshot.isComposing)
                assertFalse(engine.selectCandidateBeforeSymbol(2).consumed)
            }
        }
    }

    @Test fun literalReplacesTheExactWordWithoutChangingRanksAcrossFullPages() {
        val completions = ('a'..'o').map { "an$it" }
        val words = completions.take(7) + listOf("an", "AN", "ana") + completions.drop(7)
        EnglishInputEngine(words).use { engine ->
            engine.start(context)
            "An".forEach { engine.handle(EngineKey.Character(it.toString())) }
            val first = engine.snapshot
            assertEquals("An", first.candidates.first().text)
            assertEquals(Int.MAX_VALUE, first.candidates.first().score)
            val second = engine.changePage(PageDirection.NEXT).snapshot
            assertEquals(8, second.candidates.size)
            assertFalse(second.hasNextPage)
            assertFalse(engine.changePage(PageDirection.NEXT).consumed)
            val candidates = first.candidates.drop(1) + second.candidates
            assertEquals(completions.map { it.replaceFirstChar(Char::uppercaseChar) }, candidates.map { it.text })
            assertEquals(listOf(99_994, 99_992), candidates.slice(6..7).map { it.score })
            assertEquals("english:8:anh", second.candidates.first().id)
            assertEquals(first, engine.changePage(PageDirection.PREVIOUS).snapshot)
            engine.changePage(PageDirection.NEXT)
            assertEquals("Ano ", engine.selectCandidate(7).committedText)
            assertFalse(engine.changePage(PageDirection.PREVIOUS).consumed)
        }
    }

    @Test fun editingOrDisablingPredictionsCannotRestoreAnEarlierPage() {
        EnglishInputEngine(('a'..'z').map { "can't$it" }).use { engine ->
            engine.start(context)
            "CAN'".forEach { engine.handle(EngineKey.Character(it.toString())) }
            val first = engine.snapshot
            assertEquals("CAN'TA", first.candidates[1].text)
            assertTrue(engine.changePage(PageDirection.NEXT).consumed)
            val miss = engine.handle(EngineKey.Character("Z")).snapshot
            assertEquals("CAN'Z", miss.candidates.single().text)
            assertFalse(engine.changePage(PageDirection.NEXT).consumed)
            assertEquals(first, engine.handle(EngineKey.Backspace).snapshot)
            for (restricted in listOf(context.copy(isSensitive = true), context.copy(predictionsAllowed = false))) {
                engine.start(restricted)
                val snapshot = engine.handle(EngineKey.Character("c")).snapshot
                assertTrue(snapshot.candidates.isEmpty())
                assertFalse(engine.changePage(PageDirection.NEXT).consumed)
                assertEquals("c", engine.handle(EngineKey.Enter).committedText)
            }
        }
    }

}
