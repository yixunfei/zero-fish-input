package dev.zeroinput.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.*
import org.junit.Test

class CompositionCursorRoutingTest {
    @Test fun automaticDraftFinishDoesNotSubstituteRawSpellingForAnUnavailableSelectedSegment() {
        val engine = Engine().apply { snapshot = snapshot.copy(canUndoSelection = true, composition = "") }
        val editor = Editor()
        controller(engine, editor).use { input ->
            val before = input.state
            input.finishDraftComposition()
            assertSame(before, input.state)
            assertTrue(editor.attempts.isEmpty())
        }
    }

    @Test fun repeatingTheCurrentCaretDoesNotRebuildASelectedComposition() {
        val engine = Engine().apply { snapshot = snapshot.copy(canUndoSelection = true, composition = "查xun") }
        controller(engine, Editor()).use { input ->
            val before = input.state
            input.handle(InputCommand.SelectComposition(CompositionSelection(6), "chaxun"))
            assertSame(before, input.state)
            assertEquals(0, engine.selections)
            input.handle(InputCommand.SelectComposition(CompositionSelection(1, 6), "chaxun"))
            input.handle(InputCommand.SelectComposition(CompositionSelection(6), "chaxun"))
            assertEquals(2, engine.selections)
        }
    }

    @Test fun validSelectionOnlyUpdatesTheEngineAndStaleOrInvalidRequestsAreRejected() {
        val engine = Engine()
        val editor = Editor()
        val controller = controller(engine, editor)
        controller.handle(InputCommand.SelectComposition(CompositionSelection(1), "chaxun"))
        assertEquals(1, engine.selections)
        assertEquals(CompositionSelection(1), controller.state.snapshot.selection)
        controller.handle(InputCommand.SelectComposition(CompositionSelection(2), "old"))
        controller.handle(InputCommand.SelectComposition(CompositionSelection(99), "chaxun"))
        assertEquals(1, engine.selections)
        assertEquals(0, editor.operations)
        controller.reset()
        controller.handle(InputCommand.SelectComposition(CompositionSelection(1), "chaxun"))
        assertEquals(1, engine.selections)
        controller.close()
    }

    @Test fun passwordSessionNeverRoutesCompositionSelection() {
        val engine = Engine()
        val editor = Editor()
        val controller = controller(engine, editor, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        controller.handle(InputCommand.SelectComposition(CompositionSelection(1), "chaxun"))
        assertEquals(0, engine.selections)
        assertEquals(0, editor.operations)
        controller.close()
    }

    @Test fun backspaceAtTheBeginningNeverReachesTheEditorOrDropsThePreedit() {
        val editor = Editor()
        controller(Engine { throw UnsatisfiedLinkError() }, editor).use { input ->
            input.handle(InputCommand.SelectComposition(CompositionSelection(0), "chaxun"))
            val before = input.state.snapshot
            repeat(2) { input.handle(InputCommand.Backspace) }
            assertEquals(0, editor.operations)
            assertEquals(before, input.state.snapshot)
        }
    }

    @Test fun declinedOrFailedBackspaceReplacesOnlyTheRequestedRange() {
        val positions = listOf(CompositionSelection(2) to "caxun", CompositionSelection(4, 1) to "cun",
            CompositionSelection(0, 2) to "axun", CompositionSelection(1, 6) to "c", CompositionSelection(6, 0) to "")
        for (failure in listOf(false, true)) for ((selection, expected) in positions) {
            val editor = Editor()
            val engine = Engine { if (failure) throw UnsatisfiedLinkError() else EngineUpdate(it, consumed = false) }
            controller(engine, editor).use { input ->
                input.handle(InputCommand.SelectComposition(selection, "chaxun"))
                input.handle(InputCommand.Backspace)
                assertEquals(0, editor.deletes)
                assertEquals(listOf(expected).filter(String::isNotEmpty), editor.attempts)
                assertFalse(input.state.snapshot.isComposing)
                if (expected.isEmpty()) assertEquals(1, editor.clears)
            }
        }
    }

    @Test fun declinedBackspaceThatAlreadyRemovedTheRangeStaysInComposition() {
        val editor = Editor()
        val edited = EngineSnapshot("cun", "cun", selection = CompositionSelection(1))
        controller(Engine { EngineUpdate(edited, consumed = false) }, editor).use { input ->
            input.handle(InputCommand.SelectComposition(CompositionSelection(1, 4), "chaxun"))
            input.handle(InputCommand.Backspace)
            assertEquals(edited, input.state.snapshot)
            assertEquals(0, editor.deletes)
            assertTrue(editor.attempts.isEmpty())
        }
    }

    @Test fun discardedEngineInputCannotRestoreOldCandidatesOnRejection() {
        val editor = Editor().apply { response = CommitTextResult.REJECTED }
        controller(Engine { EngineUpdate(EngineSnapshot.Empty, consumed = false) }, editor).use { input ->
            input.handle(InputCommand.SelectComposition(CompositionSelection(1, 4), "chaxun"))
            input.handle(InputCommand.Backspace)
            assertEquals(CommitTextResult.REJECTED, input.state.commitFailure)
            assertEquals("cun", input.state.snapshot.candidates.single().text)
            input.handle(InputCommand.Text("a"))
            assertEquals(listOf("cun"), editor.attempts)
            assertEquals(0, editor.deletes)
        }
    }

    @Test fun failedEngineRangeDeletionCanOnlyRetryAnExplicitRejection() {
        for (result in listOf(CommitTextResult.REJECTED, CommitTextResult.UNKNOWN)) {
            val editor = Editor().apply { response = result }
            controller(Engine { error("fixture") }, editor).use { input ->
                input.handle(InputCommand.SelectComposition(CompositionSelection(1, 4), "chaxun"))
                input.handle(InputCommand.Backspace)
                assertEquals(result, input.state.commitFailure)
                editor.response = CommitTextResult.ACCEPTED
                input.handle(InputCommand.Enter)
                assertEquals(if (result == CommitTextResult.REJECTED) listOf("cun", "cun") else listOf("cun"),
                    editor.attempts)
                assertEquals(0, editor.deletes)
            }
        }
    }

    @Test fun declinedOrFailedTypingUsesThePublishedCaretOrRangeExactlyOnce() {
        val edits = listOf(
            Triple(CompositionSelection(0), InputCommand.Text("A"), "achaxun"),
            Triple(CompositionSelection(3), InputCommand.Text("i"), "chaixun"),
            Triple(CompositionSelection(3, 1), InputCommand.Text("e"), "cexun"),
            Triple(CompositionSelection(1, 2), InputCommand.Text("h"), "chaxun"),
            Triple(CompositionSelection(0, 6), InputCommand.Text("n"), "n"),
            Triple(CompositionSelection(3), InputCommand.InsertPinyinSeparator, "cha'xun"),
            Triple(CompositionSelection(2, 4), InputCommand.Text("'"), "ch'un"),
        )
        for (fail in listOf(false, true)) for ((range, command, expected) in edits) {
            val editor = Editor()
            val engine = Engine { if (fail) throw UnsatisfiedLinkError() else EngineUpdate(it, consumed = false) }
            controller(engine, editor).use { input ->
                input.handle(InputCommand.SelectComposition(range, "chaxun"))
                input.handle(command)
                assertEquals(listOf(expected), editor.attempts)
                assertFalse(input.state.snapshot.isComposing)
            }
        }
    }

    @Test fun alreadyAppliedReplacementDoesNotAppendAnotherLetter() {
        val edited = EngineSnapshot("cexun", "ce xun", selection = CompositionSelection(2))
        val editor = Editor()
        controller(Engine { EngineUpdate(edited, consumed = false) }, editor).use { input ->
            input.handle(InputCommand.SelectComposition(CompositionSelection(1, 3), "chaxun"))
            input.handle(InputCommand.Text("e"))
            assertTrue(editor.attempts.isEmpty())
            assertEquals(edited, input.state.snapshot)
        }
    }

    @Test fun onlyDefiniteRejectionAllowsRetryOfTheEntireReplacement() {
        for (result in listOf(CommitTextResult.REJECTED, CommitTextResult.UNKNOWN)) {
            val editor = Editor().apply { response = result }
            controller(Engine { error("fixture") }, editor).use { input ->
                input.handle(InputCommand.SelectComposition(CompositionSelection(1, 3), "chaxun"))
                input.handle(InputCommand.Text("e"))
                assertEquals(result, input.state.commitFailure)
                editor.response = CommitTextResult.ACCEPTED
                input.handle(InputCommand.Text("x"))
                assertEquals(listOf("cexun"), editor.attempts)
                input.handle(InputCommand.Space)
                val count = if (result == CommitTextResult.REJECTED) 2 else 1
                assertEquals(List(count) { "cexun" }, editor.attempts)
            }
        }
    }

    @Test fun fullReadingRejectsInteriorInsertionButStillAllowsRangeReplacement() {
        val raw = "a".repeat(128)
        val editor = Editor()
        val engine = Engine { error("fixture") }.apply {
            snapshot = EngineSnapshot(raw, raw, selection = CompositionSelection(128))
        }
        controller(engine, editor).use { input ->
            input.handle(InputCommand.SelectComposition(CompositionSelection(2), raw))
            input.handle(InputCommand.Text("b"))
            assertTrue(editor.attempts.isEmpty())
            assertEquals(raw, input.state.snapshot.rawInput)
            input.handle(InputCommand.SelectComposition(CompositionSelection(1, 3), raw))
            input.handle(InputCommand.Text("b"))
            assertEquals(listOf("ab" + "a".repeat(125)), editor.attempts)
        }
    }

    @Test fun failedCharacterCheckCannotBypassTheCursorLengthLimit() {
        val raw = "a".repeat(128)
        val editor = Editor()
        val engine = Engine().apply {
            snapshot = EngineSnapshot(raw, raw, selection = CompositionSelection(1))
            classificationFailure = true
        }
        controller(engine, editor).use { input ->
            input.handle(InputCommand.Text("b"))
            assertTrue(editor.attempts.isEmpty())
            assertEquals(raw, input.state.snapshot.rawInput)
        }
    }

    @Test fun onlyTheActiveSpellingSchemeCanTreatSemicolonAsAnEdit() {
        for (microsoft in listOf(false, true)) {
            val engine = Engine { EngineUpdate(it, consumed = false) }.apply { doublePinyin = microsoft }
            val editor = Editor()
            controller(engine, editor).use { input ->
                input.handle(InputCommand.SelectComposition(CompositionSelection(1, 3), "chaxun"))
                input.handle(InputCommand.Text(";"))
                assertEquals(if (microsoft) listOf("c;xun") else listOf("chaxun", ";"), editor.attempts)
            }
        }
    }

    @Test fun punctuationNeverReplacesTheSelectedSpelling() {
        val editor = Editor()
        controller(Engine { EngineUpdate(it, consumed = false) }, editor).use { input ->
            input.handle(InputCommand.SelectComposition(CompositionSelection(1, 3), "chaxun"))
            input.handle(InputCommand.Text(","))
            assertEquals(listOf("chaxun", ","), editor.attempts)
        }
    }

    private fun controller(engine: Engine, editor: Editor, type: Int = InputType.TYPE_CLASS_TEXT) =
        InputSessionController(editor, { engine }, Store).apply {
            start(EditorInfo().apply { inputType = type }, InputLanguage.CHINESE, PrivacyConfiguration())
            editor.operations = 0
        }

    private class Engine(private val edit: (EngineSnapshot) -> EngineUpdate = { EngineUpdate(it) }) :
        InputEngine, CompositionCursorEngine {
        var selections = 0
        var doublePinyin = false
        var classificationFailure = false
        override fun acceptsCompositionCharacter(character: Char): Boolean {
            if (classificationFailure) throw UnsatisfiedLinkError()
            return (doublePinyin && character == ';') || super.acceptsCompositionCharacter(character)
        }
        override val descriptor = EngineDescriptor("fixture", "fixture", "1", setOf(InputLanguage.CHINESE))
        override var snapshot = EngineSnapshot("chaxun", "chaxun", canSelectSyllable = true, selection = CompositionSelection(6))
        override fun start(context: EditorContext) = snapshot
        override fun selectComposition(selection: CompositionSelection): EngineUpdate {
            selections++
            snapshot = snapshot.copy(selection = selection)
            return EngineUpdate(snapshot)
        }
        override fun handle(key: EngineKey) = edit(snapshot)
        override fun selectCandidate(index: Int) = EngineUpdate(snapshot)
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot)
        override fun reset(): EngineSnapshot { snapshot = EngineSnapshot.Empty; return snapshot }
        override fun close() { reset() }
    }

    private class Editor : EditorConnection {
        var operations = 0
        var deletes = 0
        var clears = 0
        var response = CommitTextResult.ACCEPTED
        val attempts = mutableListOf<String>()
        override fun setComposingText(text: String) { operations++ }
        override fun finishComposingText() { operations++ }
        override fun clearComposingText(): Boolean { operations++; clears++; return true }
        override fun commitText(text: String) = commitTextResult(text) == CommitTextResult.ACCEPTED
        override fun commitTextResult(text: String): CommitTextResult { operations++; attempts += text; return response }
        override fun deleteBeforeCursor() { operations++; deletes++ }
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() { operations++ }
    }

    private object Store : PersonalizationStore {
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }
}
