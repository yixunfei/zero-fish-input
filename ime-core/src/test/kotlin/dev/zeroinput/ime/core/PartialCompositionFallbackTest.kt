package dev.zeroinput.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PartialCompositionFallbackTest {
    @Test fun failedDictionaryQueryNeverCommitsTheHiddenSuffixOverAFixedSegment() {
        for ((command, suffix) in listOf(InputCommand.Space to " ", InputCommand.Text(",") to ",",
            InputCommand.LiteralText("。") to "。", InputCommand.PairedText("（", "）") to "（）")) {
            val editor = Editor()
            val store = object : PagedPersonalizationStore, PersonalizationStore by Store {
                override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int) =
                    error("Fixture query failed")
            }
            InputSessionController(editor, { PartialEngine(false, withChoice = true) }, store).use { input ->
                input.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT },
                    InputLanguage.CHINESE, PrivacyConfiguration())
                input.handle(command)
                assertEquals(listOf("你hso", suffix), editor.commits)
                assertFalse(input.state.snapshot.isComposing)
            }
        }
    }

    @Test fun hiddenSuffixChoicesKeepFixedSegmentsForSpaceAndSymbolsButNotEnter() {
        for (page in listOf(
            PersonalSuggestionPage(dictionaryEditsApplied = true, suppressedDictionaryTexts = setOf("手")),
            PersonalSuggestionPage(ready = false, dictionaryEditsApplied = true, editsUnproven = true),
            PersonalSuggestionPage(ready = false, editsUnproven = true),
        )) {
            for ((command, expected) in listOf(
                InputCommand.Space to listOf("你hso", " "),
                InputCommand.Text(",") to listOf("你hso", ","),
                InputCommand.LiteralText("。") to listOf("你hso", "。"),
                InputCommand.PairedText("（", "）") to listOf("你hso", "（）"),
                InputCommand.Enter to listOf("nihso"),
            )) {
                val editor = Editor()
                controller(editor, page = page).use { input ->
                    assertTrue(input.state.snapshot.candidates.isEmpty())
                    input.handle(command)
                    assertEquals(expected, editor.commits)
                    assertFalse(input.state.snapshot.isComposing)
                }
            }
        }
    }

    @Test fun failedPartialWriteStopsPunctuationAndOnlyDefiniteRejectionAllowsAnotherAttempt() {
        for (result in listOf(CommitTextResult.REJECTED, CommitTextResult.UNKNOWN)) {
            val editor = Editor(result)
            val pending = PersonalSuggestionPage(ready = false, dictionaryEditsApplied = true, editsUnproven = true)
            controller(editor, page = pending).use { input ->
                val before = input.state.snapshot
                input.handle(InputCommand.Text(","))
                assertEquals(listOf("你hso"), editor.attempts)
                if (result == CommitTextResult.REJECTED) {
                    assertEquals(before, input.state.snapshot)
                    assertEquals(result, input.state.directCommitFailure)
                } else assertEquals(result, input.state.commitFailure)
                editor.result = CommitTextResult.ACCEPTED
                input.handle(InputCommand.Text(","))
                val expected = if (result == CommitTextResult.REJECTED) listOf("你hso", ",") else listOf("你hso")
                assertEquals(expected, editor.commits)
            }
        }
    }

    @Test fun externalCursorMoveFinishesPreeditWithoutRewritingOrDeletingEditorText() {
        val editor = Editor()
        val controller = controller(editor)
        controller.finishCompositionForCursorMove()
        assertEquals(1, editor.finishes)
        assertEquals(emptyList<String>(), editor.commits)
        assertEquals(0, editor.deletes)
        assertFalse(controller.state.snapshot.isComposing)
        controller.handle(InputCommand.Backspace)
        assertEquals(1, editor.deletes)
        controller.close()
    }

    @Test fun `enter commits the original input and only a second enter reaches the editor`() {
        val editor = Editor()
        val controller = controller(editor)
        controller.handle(InputCommand.Enter)
        assertEquals(listOf("nihso"), editor.commits)
        assertEquals(0, editor.enters)
        assertFalse(controller.state.snapshot.isComposing)
        controller.handle(InputCommand.Enter)
        assertEquals(1, editor.enters)
        controller.close()
    }

    @Test fun `literal and declined text preserve selected segments before the suffix`() {
        for (command in listOf(InputCommand.LiteralText("4"), InputCommand.Text("4"))) {
            val editor = Editor()
            val controller = controller(editor)
            controller.handle(command)
            assertEquals(listOf("你hso", "4"), editor.commits)
            assertFalse(controller.state.snapshot.isComposing)
            controller.close()
        }
    }

    @Test fun `engine failure preserves selected segments before replaying the new key`() {
        val editor = Editor()
        val controller = controller(editor, fails = true)
        controller.handle(InputCommand.Text("4"))
        assertEquals(listOf("你hso", "4"), editor.commits)
        assertFalse(controller.state.snapshot.isComposing)
        controller.close()
    }

    @Test fun uncertainEnterIsNotReplayed() {
        val editor = Editor(CommitTextResult.UNKNOWN)
        val controller = controller(editor)
        repeat(2) { controller.handle(InputCommand.Enter) }
        assertEquals(listOf("nihso"), editor.commits)
        assertEquals(CommitTextResult.UNKNOWN, controller.state.commitFailure)
        assertEquals(0, editor.enters)
        controller.close()
        assertEquals(1, editor.finishes)
        assertEquals(0, editor.clears)
    }

    @Test fun failedFallbackBlocksNewKeyUntilOldEditIsResolved() {
        for (result in listOf(CommitTextResult.REJECTED, CommitTextResult.UNKNOWN)) {
            val editor = Editor(result)
            val controller = controller(editor, fails = true)
            controller.handle(InputCommand.Text("4"))
            assertEquals(listOf("你hso"), editor.attempts)
            assertEquals(result, controller.state.commitFailure)
            editor.result = CommitTextResult.ACCEPTED
            controller.handle(InputCommand.Enter)
            assertEquals(listOf("你hso"), editor.commits)
        }
    }

    private fun controller(editor: Editor, fails: Boolean = false, page: PersonalSuggestionPage? = null): InputSessionController {
        val store = if (page == null) Store else object : PagedPersonalizationStore, PersonalizationStore by Store {
            override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int) = page
        }
        return InputSessionController(editor, { PartialEngine(fails, page != null) }, store).apply {
            start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT },
                InputLanguage.CHINESE, PrivacyConfiguration())
        }
    }

    private class PartialEngine(private val fails: Boolean, withChoice: Boolean) : InputEngine {
        override val descriptor = EngineDescriptor("partial", "partial", "1", setOf(InputLanguage.CHINESE))
        override var snapshot = EngineSnapshot("nihso", "你hso",
            candidates = if (withChoice) listOf(Candidate("suffix", "手")) else emptyList(), canUndoSelection = true)
        override fun start(context: EditorContext) = snapshot
        override fun handle(key: EngineKey): EngineUpdate {
            check(!fails) { "Fixture engine unavailable" }
            if (snapshot.candidates.isNotEmpty()) return EngineUpdate(reset(), "你手")
            return EngineUpdate(snapshot, consumed = false)
        }
        override fun selectCandidate(index: Int) = EngineUpdate(snapshot, consumed = false)
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot, consumed = false)
        override fun reset(): EngineSnapshot { snapshot = EngineSnapshot.Empty; return snapshot }
        override fun close() { reset() }
    }

    private class Editor(var result: CommitTextResult = CommitTextResult.ACCEPTED) : EditorConnection {
        val attempts = mutableListOf<String>()
        val commits = mutableListOf<String>()
        var enters = 0
        var finishes = 0
        var clears = 0
        var deletes = 0
        override fun setComposingText(text: String) { if (text.isEmpty()) clears++ }
        override fun finishComposingText() { finishes++ }
        override fun commitText(text: String) = commitTextResult(text) == CommitTextResult.ACCEPTED
        override fun commitTextResult(text: String): CommitTextResult {
            attempts += text
            if (result != CommitTextResult.REJECTED) commits += text
            return result
        }
        override fun deleteBeforeCursor() { deletes++ }
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() { enters++ }
    }

    private object Store : PersonalizationStore {
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }
}
