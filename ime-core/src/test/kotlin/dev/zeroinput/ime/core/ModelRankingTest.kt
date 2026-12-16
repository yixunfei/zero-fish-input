package dev.zeroinput.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.privacy.*
import org.junit.Assert.*
import org.junit.Test

class ModelRankingTest {
    @Test fun declinedFirstPagePreservesThePromotedWordAndItsSpaceRoute() {
        val editor = Editor()
        val engine = Engine(state().snapshot.copy(hasNextPage = true))
        InputSessionController(editor, { engine }, NoOpPersonalizationStore).use { controller ->
            controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT },
                InputLanguage.CHINESE, PrivacyConfiguration())
            assertTrue(controller.applyModelWinner(controller.state.candidateRevision, 2))
            val ranked = controller.state.snapshot
            controller.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT))
            assertEquals(ranked, controller.state.snapshot)
            assertTrue(controller.state.modelRanked)
            controller.handle(InputCommand.Space)
            assertEquals("芝士", editor.committed)
            assertEquals(2, engine.selected)
        }
    }

    @Test fun `personalization refresh preserves the model winner and its native selection route`() {
        for (index in 0..2) {
            val editor = Editor()
            val engine = Engine(state().snapshot)
            val controller = InputSessionController(editor, { engine }, NoOpPersonalizationStore)
            controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE, PrivacyConfiguration())
            try {
                assertTrue(controller.applyModelWinner(controller.state.candidateRevision, 2))
                val ranked = controller.state.snapshot
                controller.refreshPersonalization()
                assertTrue(controller.state.modelRanked)
                assertEquals(ranked, controller.state.snapshot)
                controller.handle(InputCommand.SelectCandidate(index))
                assertEquals(ranked.candidates[index].text, editor.committed)
                assertEquals(candidates.indexOfFirst { it.id == ranked.candidates[index].id }, engine.selected)
            } finally { controller.close() }
        }
    }

    @Test fun `new personal priority overrides an existing model winner`() {
        var count = 0
        val store = object : PersonalFrequencyStore {
            override fun frequenciesFor(words: List<String>, language: InputLanguage) = mapOf("指示" to count)
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
            override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
            override fun recordUse(id: String, learningAllowed: Boolean) = Unit
        }
        val controller = InputSessionController(Editor(), { Engine(state().snapshot) }, store)
        controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE, PrivacyConfiguration())
        try {
            assertTrue(controller.applyModelWinner(controller.state.candidateRevision, 2))
            count = 3
            controller.refreshPersonalization()
            assertFalse(controller.state.modelRanked)
            assertEquals("c1", controller.state.snapshot.candidates.first().id)
            assertTrue(controller.modelCandidates().isEmpty())
        } finally { controller.close() }
    }

    @Test fun `explicit ranking clear and new engine input do not retain an old winner`() {
        for (clear in listOf(true, false)) {
            val controller = InputSessionController(Editor(), { Engine(state().snapshot) }, NoOpPersonalizationStore)
            controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE, PrivacyConfiguration())
            try {
                assertTrue(controller.applyModelWinner(controller.state.candidateRevision, 2))
                if (clear) controller.clearModelRanking() else controller.handle(InputCommand.Text("x"))
                assertFalse(controller.state.modelRanked)
                assertEquals("c0", controller.state.snapshot.candidates.first().id)
            } finally { controller.close() }
        }
    }

    private object NoOpPersonalizationStore : PersonalizationStore {
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }
    private val candidates = listOf("知识", "指示", "芝士").mapIndexed { index, text ->
        Candidate("c$index", text, input = "zhishi")
    }
    private fun state() = InputSessionState(
        privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE),
        snapshot = EngineSnapshot("zhishi", "zhi shi", candidates),
    )

    @Test fun `model cannot override personal priority retained on a native route`() {
        for (useWordFrequency in listOf(false, true)) {
            var count = 3
            val store = object : PersonalFrequencyStore {
                override fun frequenciesFor(words: List<String>, language: InputLanguage) =
                    if (useWordFrequency) mapOf("芝士" to count) else emptyMap()
                override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) =
                    if (useWordFrequency) emptyList() else listOf(PersonalSuggestion("fixture", "芝士", count, "zhishi"))
                override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
                override fun recordUse(id: String, learningAllowed: Boolean) = Unit
            }
            val controller = InputSessionController(Editor(), { Engine(state().snapshot) }, store,
                personalPromotionThreshold = { 3 })
            controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE, PrivacyConfiguration())
            try {
                assertEquals("c2", controller.state.snapshot.candidates.first().id)
                assertTrue(controller.modelCandidates().isEmpty())
                assertFalse(controller.applyModelWinner(controller.state.candidateRevision, 1))
                assertEquals("c2", controller.state.snapshot.candidates.first().id)
                count = 0
                controller.refreshPersonalization()
                assertEquals(candidates, controller.modelCandidates())
            } finally { controller.close() }
        }
    }

    @Test fun `learning during a model request rejects its late winner`() {
        var count = 0
        val store = object : PersonalFrequencyStore {
            override fun frequenciesFor(words: List<String>, language: InputLanguage) = mapOf("芝士" to count)
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
            override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
            override fun recordUse(id: String, learningAllowed: Boolean) = Unit
        }
        val controller = InputSessionController(Editor(), { Engine(state().snapshot) }, store)
        controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE, PrivacyConfiguration())
        try {
            val requested = controller.state.candidateRevision
            assertEquals(candidates, controller.modelCandidates())
            count = 1
            controller.refreshPersonalization()
            assertFalse(controller.applyModelWinner(requested, 1))
            assertTrue(controller.modelCandidates().isEmpty())
            controller.updatePrivacy(PrivacyConfiguration(incognitoMode = true))
            assertTrue(controller.modelCandidates().isEmpty())
        } finally { controller.close() }
    }

    @Test fun `frozen confidence threshold preserves ties and rejects nonfinite scores`() {
        assertEquals(2, ModelRankingPolicy.winner(floatArrayOf(-4f, -3f, -1.75f)))
        assertNull(ModelRankingPolicy.winner(floatArrayOf(-4f, -3f, -1.751f)))
        assertNull(ModelRankingPolicy.winner(floatArrayOf(1f, 1f)))
        assertNull(ModelRankingPolicy.winner(floatArrayOf(Float.NaN, 2f)))
        assertNull(ModelRankingPolicy.winner(floatArrayOf(1f, Float.POSITIVE_INFINITY)))
    }

    @Test fun `private editors and explicit user choices cannot be reranked`() {
        val normal = state()
        val snapshots = listOf(
            normal.snapshot.copy(canUndoSelection = true), normal.snapshot.copy(hasPreviousPage = true),
            normal.snapshot.copy(highlightedIndex = 1), normal.snapshot.copy(rawInput = "zhi'shi"),
            normal.snapshot.copy(candidates = candidates.map { it.copy(input = "zhi") }),
            normal.snapshot.copy(candidates = candidates.map { it.copy(kind = CandidateKind.RELATED_READING) }),
            normal.snapshot.copy(candidates = candidates + Candidate("personal:1", "芝士")),
            normal.snapshot.copy(candidates = candidates.map { it.copy(text = "很好吃") }),
        )
        for (snapshot in snapshots) assertTrue(ModelRankingPolicy.eligible(normal.copy(snapshot = snapshot)).isEmpty())
        assertTrue(ModelRankingPolicy.eligible(normal.copy(language = InputLanguage.ENGLISH)).isEmpty())
        assertTrue(ModelRankingPolicy.eligible(normal.copy(languagePackKey = "custom")).isEmpty())
        assertTrue(ModelRankingPolicy.eligible(normal.copy(modelRanked = true)).isEmpty())
        for (reason in PrivacyReason.entries.filter { it != PrivacyReason.NONE }) {
            val restricted = normal.copy(privacy = SessionPrivacy(false, true, false, reason))
            assertTrue(ModelRankingPolicy.eligible(restricted).isEmpty())
        }
        assertEquals(candidates, ModelRankingPolicy.eligible(normal))
    }

    @Test fun `short words remain within original first eight and first choice must be eligible`() {
        val many = (0..20).map { Candidate("$it", "知识", input = "zhishi") }
        assertEquals(8, ModelRankingPolicy.eligible(state().copy(snapshot = state().snapshot.copy(candidates = many))).size)
        assertTrue(ModelRankingPolicy.eligible(state().copy(snapshot = state().snapshot.copy(
            candidates = listOf(Candidate("long", "知识库", input = "zhishi")) + candidates))).isEmpty())
    }

    @Test fun `tap and space route to the promoted native candidate while enter commits raw input`() {
        for (command in listOf(InputCommand.SelectCandidate(0), InputCommand.Space, InputCommand.Enter)) {
            val editor = Editor()
            val engine = Engine(state().snapshot)
            val controller = InputSessionController(editor, { engine }, NoOpPersonalizationStore)
            controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE, PrivacyConfiguration())
            val revision = controller.state.candidateRevision
            assertTrue(controller.applyModelWinner(revision, 2))
            assertFalse(controller.applyModelWinner(revision, 1))
            assertEquals(listOf("芝士", "知识", "指示"), controller.state.snapshot.candidates.map { it.text })
            controller.handle(command)
            assertEquals(if (command == InputCommand.Enter) "zhishi" else "芝士", editor.committed)
            assertEquals(if (command == InputCommand.Enter) -1 else 2, engine.selected)
        }
    }

    @Test fun `new composition privacy and page changes invalidate a model result`() {
        val controller = InputSessionController(Editor(), { Engine(state().snapshot) }, NoOpPersonalizationStore)
        controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE, PrivacyConfiguration())
        val revision = controller.state.candidateRevision
        controller.handle(InputCommand.Text("x"))
        assertFalse(controller.applyModelWinner(revision, 1))
        controller.updatePrivacy(PrivacyConfiguration(incognitoMode = true))
        assertTrue(controller.modelCandidates().isEmpty())
        controller.close()
        assertFalse(controller.applyModelWinner(controller.state.candidateRevision, 1))
    }

    @Test fun `literal punctuation commits the visible model winner before punctuation`() {
        val editor = Editor()
        val engine = Engine(state().snapshot)
        val controller = InputSessionController(editor, { engine }, NoOpPersonalizationStore)
        controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE, PrivacyConfiguration())
        assertTrue(controller.applyModelWinner(controller.state.candidateRevision, 2))
        controller.handle(InputCommand.LiteralText("。"))
        assertEquals("芝士。", editor.committed)
        assertEquals(2, engine.selected)
    }

    @Test fun `context retains only contiguous recent Chinese commits and wipes on clear`() {
        val context = CommittedModelContext()
        context.append("今天吃了芝士")
        context.append("。现在学习知识")
        assertEquals("现在学习知识", String(context.copy()))
        context.append("学".repeat(100))
        assertEquals("学".repeat(16), String(context.copy()))
        context.clear()
        assertTrue(context.copy().isEmpty())
        context.append("新词a")
        assertTrue(context.copy().isEmpty())
    }

    private class Editor : EditorConnection {
        var committed = ""
        override fun commitText(text: String): Boolean { committed += text; return true }
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = Unit
    }

    private class Engine(override var snapshot: EngineSnapshot) : InputEngine {
        var selected = -1
        override val descriptor = EngineDescriptor("fixture", "fixture", "1", setOf(InputLanguage.CHINESE))
        override fun start(context: EditorContext) = snapshot
        override fun handle(key: EngineKey): EngineUpdate { snapshot = snapshot.copy(rawInput = "new"); return EngineUpdate(snapshot) }
        override fun selectCandidate(index: Int): EngineUpdate {
            selected = index
            val text = snapshot.candidates[index].text
            snapshot = EngineSnapshot.Empty
            return EngineUpdate(snapshot, text)
        }
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot, consumed = false)
        override fun reset(): EngineSnapshot { snapshot = EngineSnapshot.Empty; return snapshot }
        override fun close() = Unit
    }
}
