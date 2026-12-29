package dev.zeroinput.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.*
import org.junit.Test

class WordAssociationControllerTest {
    @Test fun `association warmup follows the core editor and privacy gate`() {
        var warmups = 0
        val controller = InputSessionController(
            RecordingEditor(), { MemoryEngine() }, object : PersonalizationStore {
                override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) =
                    emptyList<PersonalSuggestion>()
                override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
                override fun recordUse(id: String, learningAllowed: Boolean) = Unit
            },
            onAssociationWarmup = { warmups++ },
        )
        controller.start(editor(), InputLanguage.ENGLISH, PrivacyConfiguration())
        controller.requestAssociationWarmup()
        assertEquals(1, warmups)

        controller.start(editor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            InputLanguage.ENGLISH, PrivacyConfiguration())
        controller.requestAssociationWarmup()
        assertEquals(1, warmups)
        controller.close()
    }

    @Test fun `only accepted commits offer next words and each accepted selection writes back once`() {
        val f = Fixture()
        f.commit("hello")
        assertFalse(f.controller.state.snapshot.isComposing)
        val first = f.controller.state.snapshot.candidates.single()
        assertEquals(CandidateKind.NEXT_WORD, first.kind)
        val learns = f.learning
        f.controller.handle(InputCommand.SelectCandidate(0, first.id))
        assertEquals(listOf("hello", " world"), f.editor.commits)
        assertEquals(learns + 1, f.learning)
        assertEquals(2, f.queries)
        assertNotEquals(first.id, f.controller.state.snapshot.candidates.single().id)
        f.controller.handle(InputCommand.SelectCandidate(0, first.id))
        assertEquals(2, f.editor.commits.size)
        assertEquals(learns + 1, f.learning)
    }

    @Test fun `an index alone cannot commit or learn an idle prediction`() {
        val f = Fixture()
        f.commit("hello")
        val before = f.controller.state
        val learns = f.learning
        f.controller.handle(InputCommand.SelectCandidate(0))
        assertSame(before, f.controller.state)
        assertEquals(listOf("hello"), f.editor.commits)
        assertEquals(learns, f.learning)
        assertEquals(1, f.queries)
        f.controller.handle(InputCommand.SelectCandidate(0, before.snapshot.candidates.single().id))
        assertEquals(listOf("hello", " world"), f.editor.commits)
    }

    @Test fun `an unchanged frequency refresh preserves a press until the word is accepted`() {
        val f = Fixture()
        f.commit("hello")
        val before = f.controller.state
        val click = InputCommand.SelectCandidate(0, before.snapshot.candidates.single().id)
        f.controller.refreshPersonalization()
        assertSame(before, f.controller.state)
        f.controller.handle(click)
        f.controller.handle(click)
        assertEquals(listOf("hello", " world"), f.editor.commits)
    }

    @Test fun `a disabled or failed refresh removes the visible row and never revives it`() {
        for (disable in listOf(true, false)) {
            val f = Fixture()
            f.commit("hello")
            val old = f.controller.state.snapshot.candidates.single()
            if (disable) f.enabled = false else f.failLookup = true
            f.controller.refreshPersonalization()
            assertTrue(f.controller.state.snapshot.candidates.isEmpty())
            assertEquals(if (disable) 1 else 2, f.queries)
            f.enabled = true
            f.failLookup = false
            f.controller.refreshPersonalization()
            f.controller.handle(InputCommand.SelectCandidate(0, old.id))
            assertTrue(f.controller.state.snapshot.candidates.isEmpty())
            assertEquals(listOf("hello"), f.editor.commits)
            f.commit("again")
            assertEquals(if (disable) "again" else "helloagain", f.contexts.last())
        }
    }

    @Test fun `failed commit never reaches the predictor`() {
        val f = Fixture()
        f.editor.accept = false
        f.commit("hello")
        assertEquals(0, f.queries)
        assertTrue(f.controller.state.snapshot.candidates.none { it.kind == CandidateKind.NEXT_WORD })
        assertEquals(CommitTextResult.REJECTED, f.controller.state.commitFailure)
    }

    @Test fun `rejected next word offers explicit retry without querying or learning`() {
        val f = Fixture()
        f.commit("hello")
        val old = f.controller.state.snapshot.candidates.single()
        val learns = f.learning
        f.editor.accept = false
        f.controller.handle(InputCommand.SelectCandidate(0, old.id))
        assertEquals(listOf("hello"), f.editor.commits)
        assertEquals(1, f.queries)
        assertEquals(learns, f.learning)
        assertEquals(CommitTextResult.REJECTED, f.controller.state.directCommitFailure)
        f.editor.accept = true
        f.controller.handle(InputCommand.SelectCandidate(0, f.controller.state.snapshot.candidates.single().id))
        assertEquals(listOf("hello", " world"), f.editor.commits)
        assertEquals(learns + 1, f.learning)
    }

    @Test fun `space and enter never accept a next word even after paging`() {
        for (key in listOf(InputCommand.Space, InputCommand.Enter)) {
            val f = Fixture()
            f.commit("hello")
            f.controller.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT))
            f.controller.handle(key)
            assertFalse(f.editor.commits.contains(" world"))
            if (key == InputCommand.Space) assertEquals(" ", f.editor.commits.last())
            else assertEquals(1, f.editor.enters)
            assertTrue(f.controller.state.snapshot.candidates.isEmpty())
        }
    }

    @Test fun `typing hides predictions and a delayed old candidate cannot select composition`() {
        val f = Fixture()
        f.commit("hello")
        val old = f.controller.state.snapshot.candidates.single()
        f.controller.handle(InputCommand.Text("new"))
        assertTrue(f.controller.state.snapshot.isComposing)
        assertTrue(f.controller.state.snapshot.candidates.none { it.kind == CandidateKind.NEXT_WORD })
        f.controller.handle(InputCommand.SelectCandidate(0, old.id))
        assertEquals(listOf("hello"), f.editor.commits)
    }

    @Test fun `deletion literals and explicit invalidation discard context and old routes`() {
        for (action in listOf<(Fixture) -> Unit>(
            { it.controller.handle(InputCommand.Backspace) },
            { it.controller.handle(InputCommand.LiteralText("!")) },
            { it.controller.invalidateWordAssociations() },
            { it.controller.reset() },
            { it.controller.close() },
            { it.controller.switchLanguage() },
        )) {
            val f = Fixture()
            f.commit("hello")
            val old = f.controller.state.snapshot.candidates.single()
            action(f)
            assertTrue(f.controller.state.snapshot.candidates.isEmpty())
            f.controller.handle(InputCommand.SelectCandidate(0, old.id))
            assertFalse(f.editor.commits.contains(" world"))
        }
    }

    @Test fun `disabled setting takes effect at selection without waiting for a UI callback`() {
        val f = Fixture()
        f.commit("hello")
        val old = f.controller.state.snapshot.candidates.single()
        f.enabled = false
        f.controller.handle(InputCommand.SelectCandidate(0, old.id))
        assertEquals(listOf("hello"), f.editor.commits)
        assertTrue(f.controller.state.snapshot.candidates.isEmpty())
        f.enabled = true
        assertTrue(f.controller.state.snapshot.candidates.isEmpty())
    }

    @Test fun `privacy tightening clears existing predictions and blocks future lookup`() {
        for (privacy in listOf(PrivacyConfiguration(incognitoMode = true), PrivacyConfiguration(learningEnabled = false))) {
            val f = Fixture()
            f.commit("hello")
            f.controller.updatePrivacy(privacy)
            f.commit("hello")
            assertEquals(1, f.queries)
            assertTrue(f.controller.state.snapshot.candidates.isEmpty())
        }
    }

    @Test fun `sensitive identifier unknown numeric and no learning editors never query`() {
        val types = listOf(0, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_DATETIME,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        for (type in types) {
            val f = Fixture(editorInfo = editor(type))
            f.commit("hello")
            assertEquals(0, f.queries)
        }
        val f = Fixture(editorInfo = editor().apply { imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING })
        f.commit("hello")
        assertEquals(0, f.queries)
    }

    @Test fun `lookup failure does not repeat a successful editor commit or break input`() {
        val f = Fixture(failLookup = true)
        f.commit("hello")
        assertEquals(listOf("hello"), f.editor.commits)
        assertTrue(f.controller.state.snapshot.candidates.isEmpty())
        f.commit("again")
        assertEquals(listOf("hello", "again"), f.editor.commits)
    }

    @Test fun `native conversion failure drops the round without replaying the accepted edit`() {
        var fail = true
        val f = Fixture(language = InputLanguage.CHINESE) {
            object : InputEngine by MemoryEngine(), CandidateTextNormalizer {
                override fun normalizeCandidateText(text: String): String {
                    if (fail) throw UnsatisfiedLinkError()
                    return text
                }
            }
        }
        f.controller.use { controller ->
            f.commit("你")
            assertEquals(listOf("你"), f.editor.commits)
            assertEquals(1, f.queries)
            assertEquals(1, f.learning)
            assertFalse(controller.state.snapshot.isComposing)
            assertTrue(controller.state.snapshot.candidates.isEmpty())

            fail = false
            f.commit("好")
            val id = controller.state.snapshot.candidates.single().id
            fail = true
            controller.refreshPersonalization()
            assertTrue(controller.state.snapshot.candidates.isEmpty())
            controller.handle(InputCommand.SelectCandidate(0, id))
            assertEquals(listOf("你", "好"), f.editor.commits)
            assertEquals(2, f.learning)
        }
    }

    @Test fun `unconsumed literal key breaks context before the next successful word`() {
        val f = Fixture(declinePunctuation = true)
        f.commit("hello")
        f.controller.handle(InputCommand.Text("!"))
        f.commit("again")
        assertEquals(listOf("hello", "again"), f.contexts)
        assertEquals(listOf("hello", "!", "again"), f.editor.commits)
    }

    private class Fixture(
        editorInfo: EditorInfo = editor(),
        var failLookup: Boolean = false,
        declinePunctuation: Boolean = false,
        language: InputLanguage = InputLanguage.ENGLISH,
        engineProvider: (InputLanguage) -> InputEngine = { MemoryEngine(declinePunctuation) },
    ) {
        val editor = RecordingEditor()
        var enabled = true
        var learning = 0
        var queries = 0
        val contexts = mutableListOf<String>()
        val controller = InputSessionController(editor, engineProvider, object : PersonalizationStore {
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
            override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) { learning++ }
            override fun recordUse(id: String, learningAllowed: Boolean) = Unit
        }, nextWordPredictor = NextWordPredictor { _, context, _ ->
            queries++
            contexts += context.toString()
            if (failLookup) error("Fixture failure")
            listOf(NextWordSuggestion("world", " world"))
        }, wordAssociationsEnabled = { enabled }).apply {
            start(editorInfo, language, PrivacyConfiguration())
        }
        fun commit(text: String) {
            controller.handle(InputCommand.Text(text))
            controller.handle(InputCommand.SelectCandidate(0))
        }
    }

    private class RecordingEditor : EditorConnection {
        val commits = mutableListOf<String>()
        var accept = true
        var enters = 0
        override fun commitText(text: String): Boolean { if (accept) commits += text; return accept }
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int): Boolean { enters++; return true }
        override fun sendEnterKey() { enters++ }
    }

    private class MemoryEngine(private val declinePunctuation: Boolean = false) : InputEngine {
        override val descriptor = EngineDescriptor("fixture", "fixture", "1", InputLanguage.entries.toSet())
        override var snapshot = EngineSnapshot.Empty
        override fun start(context: EditorContext) = reset()
        override fun reset(): EngineSnapshot { snapshot = EngineSnapshot.Empty; return snapshot }
        override fun close() { reset() }
        override fun handle(key: EngineKey): EngineUpdate = when (key) {
            is EngineKey.Character -> if (declinePunctuation && key.text == "!") EngineUpdate(reset(), consumed = false) else {
                snapshot = EngineSnapshot(key.text, key.text, listOf(Candidate("typed", key.text)))
                EngineUpdate(snapshot)
            }
            EngineKey.Space -> EngineUpdate(reset(), " ")
            else -> EngineUpdate(reset(), consumed = false)
        }
        override fun selectCandidate(index: Int): EngineUpdate {
            val text = snapshot.candidates.getOrNull(index)?.text.orEmpty()
            return EngineUpdate(reset(), text)
        }
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot, consumed = false)
    }

    private companion object {
        fun editor(type: Int = InputType.TYPE_CLASS_TEXT) = EditorInfo().apply {
            inputType = type
            imeOptions = EditorInfo.IME_ACTION_SEND
        }
    }
}
