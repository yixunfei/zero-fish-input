package dev.zeroinput.ime.input

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.engine.english.EnglishInputEngine
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.AiConversationNameEditor
import dev.zeroinput.ime.core.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.ime.ui.KeyboardAction
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RejectedCommitRecoveryTest {
    private val noStore = object : PersonalizationStore {
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }

    @Test fun rejectedWordStopsTheSymbolAndRetryDoesNotIntroduceASpace() {
        val editor = RejectingEditor()
        InputSessionController(editor, { EnglishInputEngine() }, noStore).use { controller ->
            controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT },
                InputLanguage.ENGLISH, PrivacyConfiguration())
            "abc".forEach { controller.handle(InputCommand.Text(it.toString())) }
            controller.handle(InputCommand.LiteralText("!"))
            assertEquals(listOf("abc"), editor.attempts)
            assertEquals(CommitTextResult.REJECTED, controller.state.commitFailure)
            editor.accept = true
            controller.recoverPendingCommit(controller.state, CommitRecoveryAction.RETRY)
            assertEquals("abc", editor.committed)
            assertNull(controller.state.commitFailure)
            controller.handle(InputCommand.LiteralText("!"))
            assertEquals("abc!", editor.committed)
        }
    }

    @Test fun retryUsesTheSavedPartialUpdateOnceAndThenResumesTheAdvancedEngine() {
        val editor = RejectingEditor()
        val engine = object : InputEngine {
            override val descriptor = EnglishInputEngine.Descriptor
            override var snapshot = EngineSnapshot.Empty
            var selections = 0
            override fun start(context: EditorContext) = reset()
            override fun reset(): EngineSnapshot { snapshot = EngineSnapshot.Empty; return snapshot }
            override fun handle(key: EngineKey): EngineUpdate {
                snapshot = EngineSnapshot("nihao", "ni hao", listOf(Candidate("first", "你好")))
                return EngineUpdate(snapshot)
            }
            override fun selectCandidate(index: Int): EngineUpdate {
                selections++
                snapshot = EngineSnapshot("hao", "hao", listOf(Candidate("rest", "好")))
                return EngineUpdate(snapshot, committedText = "你", committedInput = "ni")
            }
            override fun changePage(direction: PageDirection) = error("Frozen engines cannot page")
            override fun close() = Unit
        }
        val controller = InputSessionController(editor, { engine }, noStore)
        try {
            controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Text("nihao"))
            controller.handle(InputCommand.SelectCandidate(0))
            controller.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT))
            controller.handle(InputCommand.Text("x"))
            controller.refreshPersonalization()
            assertTrue(controller.modelCandidates().isEmpty())
            assertEquals("ni hao", editor.preedit)
            assertEquals(1, engine.selections)
            assertEquals(listOf("你"), editor.attempts)
            editor.accept = true
            val pending = controller.state
            repeat(2) { controller.recoverPendingCommit(pending, CommitRecoveryAction.RETRY) }
            assertEquals(1, engine.selections)
            assertEquals(listOf("你", "你"), editor.attempts)
            assertEquals("你", editor.committed)
            assertEquals("hao", editor.preedit)
            assertEquals(engine.snapshot, controller.state.snapshot)
            assertNull(controller.state.commitFailure)
        } finally { controller.close() }
    }

    @Test fun privacyTighteningAndResetRevokeThePendingCommitWithoutReplayingIt() {
        for (tighten in listOf(true, false)) {
            val editor = RejectingEditor()
            val controller = InputSessionController(editor, { EnglishInputEngine() }, noStore)
            try {
                controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.ENGLISH, PrivacyConfiguration())
                controller.handle(InputCommand.Text("x"))
                controller.handle(InputCommand.Space)
                val retryId = controller.state.snapshot.candidates.single().id
                if (tighten) controller.updatePrivacy(PrivacyConfiguration(incognitoMode = true)) else controller.reset()
                editor.accept = true
                controller.handle(InputCommand.SelectCandidate(0, retryId))
                assertEquals(listOf("x "), editor.attempts)
                assertNull(controller.state.commitFailure)
                assertFalse(controller.state.snapshot.isComposing)
            } finally { controller.close() }
        }
    }

    @Test fun oldRetryClicksCannotCommitANewerPendingResult() {
        val editor = RejectingEditor()
        val controller = InputSessionController(editor, { EnglishInputEngine() }, noStore)
        try {
            controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.ENGLISH, PrivacyConfiguration())
            controller.handle(InputCommand.Text("x"))
            controller.handle(InputCommand.Space)
            val old = controller.state
            controller.recoverPendingCommit(old, CommitRecoveryAction.RETRY)
            val current = controller.state
            assertNotEquals(old.snapshot.candidates.single().id, current.snapshot.candidates.single().id)
            editor.accept = true
            controller.recoverPendingCommit(old, CommitRecoveryAction.RETRY)
            controller.recoverPendingCommit(old, CommitRecoveryAction.DISMISS)
            assertEquals(2, editor.attempts.size)
            controller.recoverPendingCommit(current, CommitRecoveryAction.RETRY)
            assertEquals("x ", editor.committed)
            assertEquals(3, editor.attempts.size)
        } finally { controller.close() }
    }

    @Test fun platformRejectionKeepsTheAssociationForOneExplicitRetry() {
        lateinit var controller: InputSessionController
        val writes = mutableListOf<String>()
        var accept = true
        val platform = object : android.view.inputmethod.BaseInputConnection(android.view.View(RuntimeEnvironment.getApplication()), false) {
            override fun setComposingText(text: CharSequence, newCursorPosition: Int) = true
            override fun finishComposingText() = true
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                if (accept) writes += text.toString()
                return accept
            }
        }
        val editor = AndroidEditorConnection(onContextInvalidated = { controller.invalidateWordAssociations() },
            onTextRejected = {}, current = { platform })
        controller = InputSessionController(editor, { EnglishInputEngine() }, noStore,
            nextWordPredictor = NextWordPredictor { _, _, _ -> listOf(NextWordSuggestion("world", "world")) },
            wordAssociationsEnabled = { true })
        try {
            controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.ENGLISH, PrivacyConfiguration())
            controller.handle(InputCommand.Text("x"))
            controller.handle(InputCommand.Space)
            val next = controller.state.snapshot.candidates.single()
            accept = false
            controller.handle(InputCommand.SelectCandidate(0, next.id))
            assertEquals(CommitTextResult.REJECTED, controller.state.directCommitFailure)
            assertEquals(next, controller.state.snapshot.candidates.single())
            assertEquals(listOf("x "), writes)
            accept = true
            controller.handle(InputCommand.SelectCandidate(0, next.id))
            assertEquals(listOf("x ", "world"), writes)
        } finally { controller.close() }
    }

    @Test fun panelCommitDistinguishesAnExplicitRejectionFromAnAppliedButUnacknowledgedEdit() {
        var reject = true
        val writes = mutableListOf<String>()
        val platform = object : android.view.inputmethod.BaseInputConnection(android.view.View(RuntimeEnvironment.getApplication()), false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                if (reject) return false
                writes += text.toString()
                error("Public uncertain edit fixture")
            }
        }
        val adapter = AndroidEditorConnection(onCommitted = { error("Panel text reached prediction context") }) { platform }
        assertEquals(CommitTextResult.REJECTED, adapter.commitPanelTextResult("字"))
        assertTrue(writes.isEmpty())
        reject = false
        assertEquals(CommitTextResult.UNKNOWN, adapter.commitPanelTextResult("字"))
        assertEquals(listOf("字"), writes)
    }

    @Test fun uncertainPlatformCommitIsNeverReplayedAndBackspaceDoesNotDeleteAcceptedText() {
        val application = RuntimeEnvironment.getApplication()
        var attempts = 0
        var body = ""
        val platform = object : android.view.inputmethod.BaseInputConnection(android.view.View(application), false) {
            override fun setComposingText(text: CharSequence, newCursorPosition: Int) = true
            override fun finishComposingText() = true
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                attempts++
                body += text
                throw IllegalStateException("Public uncertain edit fixture")
            }
        }
        val adapter = AndroidEditorConnection(current = { platform })
        val controller = InputSessionController(adapter, { EnglishInputEngine() }, noStore)
        try {
            controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, InputLanguage.ENGLISH, PrivacyConfiguration())
            controller.handle(InputCommand.Text("x"))
            controller.handle(InputCommand.Space)
            assertEquals(CommitTextResult.UNKNOWN, controller.state.commitFailure)
            listOf(InputCommand.Space, InputCommand.Enter, InputCommand.SelectCandidate(0), InputCommand.Text("y"))
                .forEach(controller::handle)
            val pending = controller.state
            controller.recoverPendingCommit(pending, CommitRecoveryAction.RETRY)
            assertEquals(1, attempts)
            assertEquals("x ", body)
            controller.recoverPendingCommit(pending, CommitRecoveryAction.DISMISS)
            assertEquals("x ", body)
            assertNull(controller.state.commitFailure)
        } finally { controller.close() }
    }

    @Test fun rejectedCandidateAndSpaceWaitForExplicitRetryWithoutLearningOrOverwritingPreedit() {
        for (command in listOf(InputCommand.SelectCandidate(0), InputCommand.Space)) {
            val editor = RejectingEditor()
            var learned = 0
            val store = object : PersonalizationStore {
                override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
                override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) { learned++ }
                override fun recordUse(id: String, learningAllowed: Boolean) = Unit
            }
            val controller = InputSessionController(editor, { EnglishInputEngine(listOf("hello")) }, store,
                learnFromCommittedText = { true })
            try {
                controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT },
                    InputLanguage.ENGLISH, PrivacyConfiguration())
                "hel".forEach { controller.handle(InputCommand.Text(it.toString())) }
                controller.handle(command)
                assertTrue(controller.state.snapshot.isComposing)
                assertEquals("hel", editor.preedit)
                assertEquals(0, learned)
                editor.accept = true
                controller.handle(InputCommand.Text("x"))
                assertEquals(listOf("hel "), editor.attempts)
                assertEquals("hel", editor.preedit)
                controller.handle(command)
                assertEquals(listOf("hel ", "hel "), editor.attempts)
                assertEquals("hel ", editor.committed)
                assertFalse(controller.state.snapshot.isComposing)
                assertEquals(1, learned)
                controller.handle(InputCommand.Text("x"))
                assertEquals("x", editor.preedit)
            } finally { controller.close() }
        }
    }

    @Test fun renameDoesNotReplaceAQuestionWhenConversionExceedsCapacity() {
        val application = RuntimeEnvironment.getApplication() as ZeroInputApplication
        val draft = LocalDraftInput({ application.graph }, { false }, {}, { _, _, _ -> }, maxChars = 3)
        val editor = AiConversationNameEditor(draft::submittedText, draft::replaceCommittedText,
            renameConversation = { _, _ -> fail() }, render = {}, rejected = {})
        draft.use {
            draft.start(InputLanguage.ENGLISH)
            assertTrue(draft.replaceCommittedText("ABC"))
            draft.handle(KeyboardAction.Text("x"))
            editor.start(dev.zeroinput.ai.api.AiConversationSummary("saved", "old", 1))
            assertFalse(editor.active)
            assertEquals("ABC", draft.committedText())
            assertEquals(LocalDraftInput.SubmissionBlockReason.LENGTH_LIMIT, draft.submissionBlockReason)
            draft.handle(KeyboardAction.Backspace)
            editor.start(dev.zeroinput.ai.api.AiConversationSummary("saved", "old", 1))
            assertTrue(editor.active)
            assertEquals("old", draft.committedText())
            draft.handle(KeyboardAction.LiteralText("!"))
            editor.save()
            assertTrue(editor.active)
            editor.cancel()
            assertEquals("ABC", draft.submittedText())
        }
    }

    @Test fun rejectedInsertionAtStartCanBeDismissedWithoutLosingTheSuffix() {
        val application = RuntimeEnvironment.getApplication() as ZeroInputApplication
        var caret = dev.zeroinput.ime.ui.DraftCaretUi(0, 0)
        LocalDraftInput({ application.graph }, { false }, {}, { _, _, _ -> }, maxChars = 3,
            renderCaret = { caret = it }).use { draft ->
            draft.start(InputLanguage.ENGLISH)
            assertTrue(draft.replaceCommittedText("ABC"))
            draft.handle(KeyboardAction.MoveDraftCaret(0, caret.revision))
            draft.handle(KeyboardAction.LiteralText("!"))
            draft.handle(KeyboardAction.MoveDraftCaret(3, caret.revision))
            assertEquals(0, caret.offset)
            assertNull(draft.submittedChars())
            draft.handle(KeyboardAction.Backspace)
            assertEquals("ABC", draft.submittedText())
            draft.handle(KeyboardAction.MoveDraftCaret(3, caret.revision))
            draft.command(InputCommand.Backspace)
            assertEquals("AB", draft.submittedText())
        }
    }

    @Test fun clearAndCloseNeverRenderTheDiscardedDraftAgain() {
        val application = RuntimeEnvironment.getApplication() as ZeroInputApplication
        val rendered = mutableListOf<String>()
        val draft = LocalDraftInput({ application.graph }, { false }, {}, { value, code, _ -> rendered += value + code },
            maxChars = 12)
        draft.use {
            draft.start(InputLanguage.ENGLISH)
            for (discard in listOf(draft::clear, draft::close)) {
                draft.replaceCommittedText("sample")
                draft.handle(KeyboardAction.Text("x"))
                rendered.clear()
                discard()
                assertTrue(rendered.isNotEmpty() && rendered.all(String::isEmpty))
            }
        }
    }

    @Test fun fullDraftKeepsRefusingSubmissionUntilTheRejectedCompositionIsCancelled() {
        val application = RuntimeEnvironment.getApplication() as ZeroInputApplication
        var last = InputSessionState()
        var caret = dev.zeroinput.ime.ui.DraftCaretUi(0, 0)
        var limits = 0
        val draft = LocalDraftInput({ application.graph }, { false }, {}, { _, _, state -> last = state }, maxChars = 3,
            onLengthLimit = { limits++ }, renderCaret = { caret = it })
        try {
            draft.start(InputLanguage.ENGLISH)
            draft.replaceCommittedText("ABC")
            draft.handle(KeyboardAction.Text("x"))
            draft.command(InputCommand.SelectCandidate(0))
            assertTrue(last.snapshot.isComposing)
            assertEquals(1, limits)
            draft.handle(KeyboardAction.MoveDraftCaret(0, caret.revision))
            assertEquals(1, limits)
            repeat(2) { assertNull(draft.submittedChars()) }
            assertEquals(LocalDraftInput.SubmissionBlockReason.LENGTH_LIMIT, draft.submissionBlockReason)
            assertNull(draft.submittedText())
            draft.handle(KeyboardAction.Backspace)
            assertFalse(last.snapshot.isComposing)
            assertNull(draft.submissionBlockReason)
            val acceptedPrefix = requireNotNull(draft.submittedChars())
            try { assertEquals("ABC", String(acceptedPrefix)) } finally { acceptedPrefix.fill('\u0000') }
            draft.handle(KeyboardAction.Backspace)
            draft.handle(KeyboardAction.Backspace)
            draft.handle(KeyboardAction.Text("x"))
            draft.command(InputCommand.SelectCandidate(0))
            val submitted = requireNotNull(draft.submittedChars())
            try { assertEquals("Ax ", String(submitted)) } finally { submitted.fill('\u0000') }
        } finally { draft.close() }
    }

    @Test fun exactUtf8BudgetCanSubmitWithoutDeletingAcceptedTextAfterCancellingRejectedInput() {
        val application = RuntimeEnvironment.getApplication() as ZeroInputApplication
        val draft = LocalDraftInput({ application.graph }, { false }, {}, { _, _, _ -> },
            maxChars = 2048, maxUtf8Bytes = 2048, emitCommittedText = false, preserveTextOnRejectedBackspace = true)
        try {
            draft.start(InputLanguage.ENGLISH)
            val accepted = "汉".repeat(682) + "ab"
            assertTrue(draft.replaceCommittedText(accepted))
            draft.handle(KeyboardAction.LiteralText("汉"))
            repeat(2) { assertNull(draft.submittedChars()) }
            assertEquals(LocalDraftInput.SubmissionBlockReason.LENGTH_LIMIT, draft.submissionBlockReason)
            draft.handle(KeyboardAction.Backspace)
            val chars = requireNotNull(draft.submittedChars())
            try { assertEquals(accepted, String(chars)) } finally { chars.fill('\u0000') }
            assertNull(draft.submissionBlockReason)
        } finally { draft.close() }
    }

    @Test fun directLiteralPairedAndNewlineRejectionsConsumeOnlyTheFirstBackspace() {
        val application = RuntimeEnvironment.getApplication() as ZeroInputApplication
        for (action in listOf(KeyboardAction.LiteralText("x"), KeyboardAction.PairedText("(", ")"), KeyboardAction.Enter)) {
            val draft = LocalDraftInput({ application.graph }, { false }, {}, { _, _, _ -> }, maxChars = 3,
                preserveTextOnRejectedBackspace = true)
            try {
                draft.start(InputLanguage.ENGLISH)
                assertTrue(draft.replaceCommittedText("ABC"))
                draft.handle(action)
                assertNull(draft.submittedChars())
                draft.command(InputCommand.Backspace)
                assertEquals("ABC", draft.submittedText())
                draft.command(InputCommand.Backspace)
                assertEquals("AB", draft.submittedText())
            } finally { draft.close() }
        }
    }

    @Test fun smallerSuccessfulEditCannotAcknowledgeAnEarlierDirectRejection() {
        val application = RuntimeEnvironment.getApplication() as ZeroInputApplication
        var notices = 0
        LocalDraftInput({ application.graph }, { false }, {}, { _, _, _ -> }, maxChars = 4,
            onLengthLimit = { notices++ }).use { draft ->
            draft.start(InputLanguage.ENGLISH)
            for (edit in listOf(KeyboardAction.PairedText("(", ")"), KeyboardAction.LiteralText("😀"))) {
                assertTrue(draft.replaceCommittedText("ABC"))
                draft.handle(edit)
                draft.handle(KeyboardAction.Text("1"))
                assertEquals("ABC1", draft.committedText())
                assertEquals(LocalDraftInput.SubmissionBlockReason.LENGTH_LIMIT, draft.submissionBlockReason)
                val before = notices
                assertNull(draft.submittedText())
                assertNull(draft.submittedChars())
                assertTrue(notices > before)
                draft.handle(KeyboardAction.Backspace)
                assertEquals("ABC", draft.submittedText())
                assertNull(draft.submissionBlockReason)
            }
        }
    }

    @Test fun ordinaryDraftKeepsItsExistingBackspaceDeletionAfterLiteralRejection() {
        val application = RuntimeEnvironment.getApplication() as ZeroInputApplication
        val draft = LocalDraftInput({ application.graph }, { false }, {}, { _, _, _ -> }, maxChars = 3)
        try {
            draft.start(InputLanguage.ENGLISH)
            assertTrue(draft.replaceCommittedText("ABC"))
            draft.handle(KeyboardAction.LiteralText("x"))
            assertNull(draft.submittedChars())
            draft.handle(KeyboardAction.Backspace)
            assertEquals("AB", draft.submittedText())
        } finally { draft.close() }
    }

    private class RejectingEditor : EditorConnection {
        var accept = false
        var preedit = ""
        var committed = ""
        val attempts = mutableListOf<String>()
        override fun setComposingText(text: String) { preedit = text }
        override fun finishComposingText() = Unit
        override fun commitText(text: String): Boolean {
            attempts += text
            if (!accept) return false
            preedit = ""
            committed += text
            return true
        }
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = Unit
    }
}
