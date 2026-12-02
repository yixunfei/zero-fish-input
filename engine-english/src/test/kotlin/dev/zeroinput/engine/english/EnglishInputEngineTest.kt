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

}
