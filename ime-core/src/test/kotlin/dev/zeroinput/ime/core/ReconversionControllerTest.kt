package dev.zeroinput.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.*
import org.junit.Test

class ReconversionControllerTest {
    @Test fun implicitSelectionBeforeLiteralOrPairCannotReopenTheWordEvenIfTheSymbolIsRejected() {
        for (command in listOf(InputCommand.LiteralText("!"), InputCommand.PairedText("(", ")"))) {
            for (outcome in CommitTextResult.entries) {
                val editor = Editor().apply { symbolResult = outcome }
                InputSessionController(editor, { Engine() }, Store()).use { controller ->
                    controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
                    controller.handle(InputCommand.Text("nihao"))
                    controller.handle(command)
                    assertEquals(listOf("你好", if (command is InputCommand.PairedText) "()" else "!"), editor.commits)
                    assertFalse(controller.state.canReconvert)
                    controller.handle(InputCommand.ReconvertLast)
                    assertEquals(0, editor.reopens)
                }
            }
        }
    }

    @Test fun aRestartDuringSymbolCommitRetainsTheNewSessionsReconversion() {
        val editor = Editor()
        InputSessionController(editor, { Engine() }, Store()).use { controller ->
            controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Text("nihao"))
            editor.onSymbol = {
                controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
                controller.handle(InputCommand.Text("nihso"))
                controller.handle(InputCommand.SelectCandidate(0))
            }
            controller.handle(InputCommand.LiteralText("!"))
            assertTrue(controller.state.canReconvert)
            controller.handle(InputCommand.ReconvertLast)
            assertEquals("nihso", controller.state.snapshot.rawInput)
        }
    }

    @Test fun nativeRoutePreservesTheTypedCodeEvenWhenTheSameWordHasAPersonalReading() {
        val editor = Editor()
        val store = Store().apply { duplicate = true }
        InputSessionController(editor, { Engine() }, store).use { controller ->
            controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Text("ni'hk"))
            assertEquals("fixture", controller.state.snapshot.candidates.single().id)
            controller.handle(InputCommand.SelectCandidate(0))
            assertEquals("nihao", store.reading)
            controller.handle(InputCommand.ReconvertLast)
            assertEquals("ni'hk", controller.state.snapshot.rawInput)
            assertEquals(1, editor.reopens)
        }
    }

    @Test fun invalidRestoreNeverReopensOrReplacesTheCommittedWord() {
        val valid = EngineSnapshot("nihao", "ni hao", emptyList())
        for (result in listOf(
            EngineUpdate(valid, consumed = false),
            EngineUpdate(valid, committedText = "你好"),
            EngineUpdate(valid.copy(rawInput = "ni")),
            EngineUpdate(valid.copy(composition = "")),
            EngineUpdate(valid.copy(canUndoSelection = true)),
            EngineUpdate(valid.copy(selection = CompositionSelection(2))),
        )) {
            val engine = Engine()
            val editor = Editor()
            InputSessionController(editor, { engine }, Store()).use { controller ->
                controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
                controller.handle(InputCommand.Text("nihao"))
                controller.handle(InputCommand.SelectCandidate(0))
                assertTrue(controller.state.canReconvert)
                engine.restoreResult = result
                editor.invalidated = false
                controller.handle(InputCommand.ReconvertLast)
                assertEquals(0, editor.reopens)
                assertTrue(editor.invalidated)
                assertFalse(controller.state.canReconvert)
                assertFalse(controller.state.snapshot.isComposing)
                assertFalse(engine.snapshot.isComposing)
                engine.restoreResult = null
                controller.handle(InputCommand.ReconvertLast)
                assertEquals(0, editor.reopens)
                assertEquals(listOf("你好"), editor.commits)
                controller.handle(InputCommand.Text("ni"))
                assertEquals("ni", controller.state.snapshot.rawInput)
            }
        }
    }

    @Test fun `canonical reading is used for completed learning and failed reopening does not mutate the editor`() {
        val engine = Engine()
        val editor = Editor()
        val store = Store()
        val controller = InputSessionController(editor, { engine }, store)
        controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("nihso"))
        controller.handle(InputCommand.SelectCandidate(0))
        assertEquals("nihao", store.reading)
        assertTrue(controller.state.canReconvert)
        editor.allow = false
        controller.handle(InputCommand.ReconvertLast)
        assertFalse(controller.state.canReconvert)
        assertFalse(controller.state.snapshot.isComposing)
        assertEquals(listOf("你好"), editor.commits)
        controller.handle(InputCommand.ReconvertLast)
        assertEquals(1, editor.reopens)
    }

    @Test fun `successful reconversion keeps the restored composition visible`() {
        val engine = Engine()
        val editor = Editor()
        val controller = InputSessionController(editor, { engine }, Store())
        controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("nihao"))
        controller.handle(InputCommand.SelectCandidate(0))

        controller.handle(InputCommand.ReconvertLast)

        assertTrue(controller.state.snapshot.isComposing)
        assertEquals("nihao", controller.state.snapshot.rawInput)
        assertEquals("你好", controller.state.snapshot.candidates.single().text)
    }

    @Test fun `session changes privacy tightening reset and continued typing revoke the recent word`() {
        for (action in 0..4) {
            val engine = Engine()
            val editor = Editor()
            val controller = InputSessionController(editor, { engine }, Store())
            controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Text("nihao"))
            controller.handle(InputCommand.SelectCandidate(0))
            assertTrue(controller.state.canReconvert)
            when (action) {
                0 -> controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
                1 -> controller.updatePrivacy(PrivacyConfiguration(incognitoMode = true))
                2 -> controller.reset()
                3 -> controller.handle(InputCommand.Text("a"))
                4 -> controller.close()
            }
            assertFalse(controller.state.canReconvert)
            controller.handle(InputCommand.ReconvertLast)
            assertEquals(0, editor.reopens)
            controller.close()
        }
    }

    @Test fun `unverified corrected reading cannot create a learned phrase`() {
        val engine = Engine().apply { learnable = false }
        val store = Store()
        val controller = InputSessionController(Editor(), { engine }, store)
        controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("nihso"))
        controller.handle(InputCommand.SelectCandidate(0))
        assertEquals("", store.reading)
    }

    private fun info() = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
    private class Engine : InputEngine, CompositionEditingEngine {
        var learnable = true
        var restoreResult: EngineUpdate? = null
        override val descriptor = EngineDescriptor("fixture", "fixture", "1", setOf(InputLanguage.CHINESE))
        override var snapshot = EngineSnapshot.Empty
        override fun start(context: EditorContext) = reset()
        override fun handle(key: EngineKey): EngineUpdate = when (key) {
            is EngineKey.Character -> restoreComposition(key.text)
            else -> EngineUpdate(snapshot, consumed = false)
        }
        override fun selectCandidate(index: Int) = EngineUpdate(reset(), "你好", committedInput = "nihao", learnable = learnable)
        override fun restoreComposition(input: String): EngineUpdate {
            restoreResult?.let { snapshot = it.snapshot; return it }
            snapshot = EngineSnapshot(input, input, listOf(Candidate("fixture", "你好")))
            return EngineUpdate(snapshot)
        }
        override fun undoSelection() = EngineUpdate(snapshot, consumed = false)
        override fun selectSyllable() = EngineUpdate(snapshot, consumed = false)
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot, consumed = false)
        override fun reset(): EngineSnapshot { snapshot = EngineSnapshot.Empty; return snapshot }
        override fun close() { reset() }
    }

    private class Editor : EditorConnection, ReconversionEditorConnection {
        var symbolResult = CommitTextResult.ACCEPTED
        var onSymbol: () -> Unit = {}
        var allow = true
        var invalidated = false
        var reopens = 0
        val commits = ArrayList<String>()
        override fun reopenCommittedText(expectedText: String): Boolean { reopens++; return allow }
        override fun invalidateReconversion() { invalidated = true }
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun commitText(text: String): Boolean { commits += text; return true }
        override fun commitTextResult(text: String): CommitTextResult {
            commitText(text)
            if (text != "!" && text != "()") return CommitTextResult.ACCEPTED
            onSymbol()
            return symbolResult
        }
        override fun commitPairedTextResult(text: String, cursorOffset: Int) = commitTextResult(text)
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = Unit
    }
    private class Store : PersonalizationStore {
        var reading = ""
        var duplicate = false
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) =
            if (duplicate) listOf(PersonalSuggestion("local", "你好", 3, "nihao")) else emptyList()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) { reading = shortcut }
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }
}
