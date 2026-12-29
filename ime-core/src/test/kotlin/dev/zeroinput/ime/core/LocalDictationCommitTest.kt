package dev.zeroinput.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.*
import org.junit.Test

class LocalDictationCommitTest {
    @Test fun onePrivateEditKeepsTypedLettersAndSelectedSegmentsWithoutLearning() {
        for ((snapshot, expected) in listOf(
            EngineSnapshot.Empty to "后文",
            EngineSnapshot("nihao", "ni hao") to "nihao后文",
            EngineSnapshot("nihao", "你hao", canUndoSelection = true) to "你hao后文",
        )) {
            val editor = Editor()
            controller(editor, snapshot).use { input ->
                assertEquals(CommitTextResult.ACCEPTED, input.commitLocalDictation("后文"))
                assertTrue(editor.edits == listOf(expected))
                assertFalse(input.state.snapshot.isComposing)
                assertFalse(input.state.canReconvert)
                assertEquals(0, editor.spanChanges)
                assertEquals(0, editor.learning)
            }
        }
    }

    @Test fun candidateRefreshDuringDictationKeepsThePrefixOnlyOnExplicitRejection() {
        for (outcome in CommitTextResult.entries) {
            val editor = Editor().apply { result = outcome }
            controller(editor).use { input ->
                editor.duringCommit = {
                    val before = input.state
                    input.refreshPersonalization()
                    assertNotSame(before, input.state)
                }
                assertEquals(outcome, input.commitLocalDictation("后文"))
                assertEquals(outcome == CommitTextResult.REJECTED, input.state.snapshot.isComposing)
                assertNull(input.state.commitFailure)
                input.recoverPendingCommit(input.state, CommitRecoveryAction.RETRY)
                assertTrue(editor.edits == listOf("ni后文"))
                assertEquals(0, editor.spanChanges)
                assertEquals(0, editor.learning)
            }
        }
    }

    @Test fun nestedDictationAndSubtypeChangesCannotReuseThePendingPrefix() {
        val editor = Editor()
        controller(editor).use { input ->
            editor.duringCommit = {
                editor.duringCommit = {}
                assertEquals(CommitTextResult.REJECTED, input.commitLocalDictation("另一次"))
                input.switchLanguage()
                assertFalse(input.handoffComposition(16) { true })
            }
            assertEquals(CommitTextResult.ACCEPTED, input.commitLocalDictation("后文"))
            assertTrue(editor.edits == listOf("ni后文"))
            assertEquals(InputLanguage.CHINESE, input.state.language)
            assertFalse(input.state.snapshot.isComposing)
            assertEquals(0, editor.spanChanges)
        }
    }

    @Test fun anUncertainEditCannotReplayTheTranscriptOrThePrefix() {
        val editor = Editor().apply { result = CommitTextResult.UNKNOWN }
        controller(editor).use { input ->
            assertEquals(CommitTextResult.UNKNOWN, input.commitLocalDictation("后文"))
            assertFalse(input.state.snapshot.isComposing)
            assertNull(input.state.commitFailure)
            input.recoverPendingCommit(input.state, CommitRecoveryAction.RETRY)
            input.reset()
            assertEquals(1, editor.edits.size)
            assertEquals(0, editor.spanChanges)
            assertEquals(0, editor.learning)
        }
    }

    @Test fun synchronousRebindingDoesNotResetTheNewEditor() {
        val editor = Editor()
        controller(editor).use { input ->
            editor.duringCommit = { input.start(info(), InputLanguage.CHINESE, PrivacyConfiguration()) }
            assertEquals(CommitTextResult.ACCEPTED, input.commitLocalDictation("后文"))
            assertTrue(input.state.snapshot.isComposing)
            assertEquals(1, editor.edits.size)
        }
    }

    @Test fun invalidResultsClosedSessionsAndRestrictedEditorsCannotDispatch() {
        val editor = Editor()
        val input = controller(editor)
        input.use {
            assertEquals(CommitTextResult.REJECTED, input.commitLocalDictation("  "))
            assertEquals(CommitTextResult.REJECTED, input.commitLocalDictation("a".repeat(4097)))
            assertTrue(input.state.snapshot.isComposing)
            input.updatePrivacy(PrivacyConfiguration(incognitoMode = true))
            assertEquals(CommitTextResult.REJECTED, input.commitLocalDictation("后文"))
            for (restricted in listOf(info().apply { inputType = InputType.TYPE_NULL },
                info().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD },
                info().apply { imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING })) {
                input.start(restricted, InputLanguage.CHINESE, PrivacyConfiguration())
                assertEquals(CommitTextResult.REJECTED, input.commitLocalDictation("后文"))
            }
            input.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
        }
        assertEquals(CommitTextResult.REJECTED, input.commitLocalDictation("后文"))
        assertTrue(editor.edits.isEmpty())
    }

    private fun info() = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }

    private fun controller(editor: Editor, initial: EngineSnapshot = EngineSnapshot("ni", "ni")) =
        InputSessionController(editor, { Engine(initial) }, editor, learnFromCommittedText = { true }).apply {
            start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
        }

    private class Engine(override val snapshot: EngineSnapshot) : InputEngine {
        override val descriptor = EngineDescriptor("fixture", "Fixture", "1", setOf(InputLanguage.CHINESE))
        override fun start(context: EditorContext) = snapshot
        override fun handle(key: EngineKey): EngineUpdate = error("Unexpected key")
        override fun selectCandidate(index: Int): EngineUpdate = error("Unexpected selection")
        override fun changePage(direction: PageDirection): EngineUpdate = error("Unexpected page")
        override fun reset() = EngineSnapshot.Empty
        override fun close() = Unit
    }

    private class Editor : PanelEditorConnection, PersonalizationStore {
        var spanChanges = 0
        var learning = 0
        var duringCommit: () -> Unit = {}
        val edits = mutableListOf<String>()
        var result = CommitTextResult.ACCEPTED
        override fun commitPanelTextResult(text: String): CommitTextResult {
            edits += text
            duringCommit()
            return result
        }
        override fun commitText(text: String): Boolean = error("Unexpected ordinary commit")
        override fun setComposingText(text: String) { spanChanges++ }
        override fun finishComposingText() { spanChanges++ }
        override fun deleteBeforeCursor() = error("Unexpected deletion")
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = error("Unexpected enter")
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) { learning++ }
        override fun recordUse(id: String, learningAllowed: Boolean) { learning++ }
    }
}
