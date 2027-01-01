package dev.zeroinput.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.*
import org.junit.Test

class EditorReentryTest {
    @Test fun refusedWholeClearKeepsTheOriginalSnapshotUntilAConfirmedRetry() {
        val editor = object : Editor() {
            var attempts = 0
            override fun clearComposingTextResult(): CommitTextResult {
                attempts++
                return if (attempts < 3) CommitTextResult.REJECTED else CommitTextResult.ACCEPTED
            }
        }
        input(editor).use { controller ->
            controller.handle(InputCommand.Text("ni"))
            val before = controller.state.snapshot
            controller.clearCompositionByUser()
            repeat(2) {
                assertEquals(CommitTextResult.REJECTED, controller.state.commitFailure)
                assertTrue(controller.state.clearingComposition)
                assertSame(before, controller.state.snapshot)
                controller.handle(InputCommand.Space)
                controller.recoverPendingCommit(controller.state, CommitRecoveryAction.RETRY)
            }
            assertEquals(3, editor.attempts)
            assertNull(controller.state.commitFailure)
            assertFalse(controller.state.snapshot.isComposing)
            assertEquals(0, editor.commits + editor.deletes + editor.learning)
            controller.handle(InputCommand.Text("ma"))
            assertTrue(controller.state.snapshot.rawInput == "ma")
        }
    }

    @Test fun unknownWholeClearOrHandoffCannotMoveThePreeditOrRetryDeletion() {
        for (transfer in listOf(false, true)) {
            val editor = object : Editor() {
                var attempts = 0
                override fun clearComposingTextResult(): CommitTextResult { attempts++; return CommitTextResult.UNKNOWN }
                override fun clearComposingText(): Boolean = error("Unexpected automatic clear")
            }
            input(editor).use { controller ->
                controller.handle(InputCommand.Text("ni"))
                if (transfer) assertFalse(controller.handoffComposition(8) { true })
                else controller.clearCompositionByUser()
                assertEquals(CommitTextResult.UNKNOWN, controller.state.commitFailure)
                controller.recoverPendingCommit(controller.state, CommitRecoveryAction.RETRY)
                assertFalse(controller.handoffComposition(8) { error("Stale preedit was transferred") })
                controller.handle(InputCommand.Enter)
                assertEquals(1, editor.attempts)
                assertEquals(0, editor.deletes + editor.commits)
            }
        }
    }

    @Test fun failedHandoffLeavesTheOriginalCompositionEditableAndSessionCloseStillCleansUp() {
        val editor = object : Editor() {
            var releases = 0
            override fun clearComposingTextResult() = CommitTextResult.REJECTED
            override fun clearComposingText(): Boolean { releases++; return true }
        }
        input(editor).use { controller ->
            controller.handle(InputCommand.Text("n"))
            val before = controller.state
            assertFalse(controller.handoffComposition(8) { true })
            assertSame(before, controller.state)
            assertEquals(0, editor.releases)
        }
        assertEquals(1, editor.releases)
    }

    @Test fun rejectedLastCharacterClearWaitsForAnExplicitRetryOnTheSameEdit() {
        val editor = object : Editor() {
            var clears = 0
            override fun clearComposingText(): Boolean = ++clears > 1
        }
        input(editor).use { controller ->
            controller.handle(InputCommand.Text("n"))
            controller.handle(InputCommand.Backspace)
            val rejected = controller.state
            assertEquals(CommitTextResult.REJECTED, rejected.commitFailure)
            assertTrue(rejected.clearingComposition)
            assertTrue(rejected.snapshot.rawInput == "n" && rejected.snapshot.candidates.isEmpty())
            controller.handle(InputCommand.Text("i"))
            controller.handle(InputCommand.Space)
            controller.handle(InputCommand.Enter)
            controller.recoverPendingCommit(rejected, CommitRecoveryAction.RETRY)
            assertEquals(1, editor.clears)
            controller.recoverPendingCommit(controller.state, CommitRecoveryAction.RETRY)
            assertEquals(2, editor.clears)
            assertFalse(controller.state.snapshot.isComposing)
            assertNull(controller.state.commitFailure)
            assertEquals(0, editor.commits + editor.deletes + editor.learning)
        }
    }

    @Test fun uncertainOrDismissedClearCannotEraseAnotherCharacter() {
        for (result in listOf(CommitTextResult.UNKNOWN, CommitTextResult.REJECTED)) {
            val editor = object : Editor() {
                var clears = 0
                override fun clearComposingTextResult(): CommitTextResult { clears++; return result }
                override fun clearComposingText(): Boolean = error("Unexpected automatic clear")
            }
            input(editor).use { controller ->
                controller.handle(InputCommand.Text("n"))
                controller.handle(InputCommand.Backspace)
                assertEquals(result, controller.state.commitFailure)
                if (result == CommitTextResult.UNKNOWN) {
                    controller.recoverPendingCommit(controller.state, CommitRecoveryAction.RETRY)
                }
                controller.recoverPendingCommit(controller.state, CommitRecoveryAction.DISMISS)
                assertFalse(controller.state.snapshot.isComposing)
                assertEquals(1, editor.clears)
                assertEquals(0, editor.deletes)
            }
        }
    }

    @Test fun restartDuringClearDoesNotPublishOldFailureOrRetryTheDeletion() {
        lateinit var controller: InputSessionController
        val editor = object : Editor() {
            var clears = 0
            override fun clearComposingTextResult(): CommitTextResult {
                clears++
                restartWithNewInput(controller)
                return CommitTextResult.REJECTED
            }
        }
        controller = input(editor)
        controller.use {
            it.handle(InputCommand.Text("n"))
            it.handle(InputCommand.Backspace)
            assertEquals(1, editor.clears)
            assertTrue(it.state.snapshot.rawInput == "ma")
            assertNull(it.state.commitFailure)
            assertEquals(0, editor.deletes)
        }
    }

    @Test fun directWritesKeepTheirOwnReplyAndRejectNestedKeys() {
        for (sensitive in listOf(false, true)) {
            for (command in listOf(InputCommand.Text("4"), InputCommand.LiteralText("!"), InputCommand.PairedText("(", ")"))) {
                for (result in CommitTextResult.entries) {
                    val editor = Editor().apply { outcome = result }
                    input(editor).use { controller ->
                        if (sensitive) controller.start(info().apply {
                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                        }, InputLanguage.CHINESE, PrivacyConfiguration())
                        editor.duringCommit = {
                            controller.handle(command)
                            controller.handle(InputCommand.Backspace)
                            controller.switchLanguage()
                        }
                        controller.handle(command)
                        assertEquals(1, editor.commits)
                        assertEquals(0, editor.deletes)
                        assertEquals(InputLanguage.CHINESE, controller.state.language)
                        assertEquals(result.takeUnless { it == CommitTextResult.ACCEPTED }, controller.state.directCommitFailure)
                        controller.handle(command)
                        assertEquals(2, editor.commits)
                    }
                }
            }
        }
    }

    @Test fun preeditCallbackCannotSubmitThePreviousSpelling() {
        val editor = Editor()
        input(editor).use { controller ->
            controller.handle(InputCommand.Text("n"))
            editor.duringPreedit = {
                controller.handle(InputCommand.Enter)
                controller.switchLanguage()
            }
            controller.handle(InputCommand.Text("ni"))
            assertEquals(0, editor.commits)
            assertEquals(InputLanguage.CHINESE, controller.state.language)
            assertEquals("ni", controller.state.snapshot.rawInput)
            controller.handle(InputCommand.Enter)
            assertEquals(1, editor.commits)
        }
    }

    @Test fun deleteAndSearchCallbacksCannotRepeatTheKey() {
        val editor = Editor()
        input(editor).use { controller ->
            editor.duringDelete = { controller.handle(InputCommand.Backspace) }
            controller.handle(InputCommand.Backspace)
            assertEquals(1, editor.deletes)
            editor.duringAction = {
                editor.duringAction = null
                controller.handle(InputCommand.Enter)
            }
            controller.handle(InputCommand.Enter)
            assertEquals(1, editor.actions)
            assertEquals(1, editor.enters)
        }
    }

    @Test fun restartDuringDirectWriteAllowsNewInputWithoutPublishingThePreviousFailure() {
        val editor = Editor().apply { outcome = CommitTextResult.REJECTED }
        input(editor).use { controller ->
            editor.duringCommit = { restartWithNewInput(controller) }
            controller.handle(InputCommand.LiteralText("!"))
            assertEquals("ma", controller.state.snapshot.rawInput)
            assertNull(controller.state.directCommitFailure)
        }
    }

    @Test fun restartWhileCancellingEditorWorkCannotClearTheNewPreedit() {
        val editor = object : Editor(), CommitConfirmingEditorConnection {
            var onCancel: (() -> Unit)? = null
            override fun cancelPendingEditorWork() {
                val action = onCancel
                onCancel = null
                action?.invoke()
            }
            override fun commitTextWithConfirmation(text: String, onConfirmed: () -> Unit) = commitTextResult(text)
        }
        input(editor).use { controller ->
            controller.handle(InputCommand.Text("ni"))
            var editsAfterRestart = -1
            editor.onCancel = {
                restartWithNewInput(controller)
                editsAfterRestart = editor.spanEdits
            }
            controller.reset()
            assertEquals("ma", controller.state.snapshot.rawInput)
            assertEquals(editsAfterRestart, editor.spanEdits)
        }
    }

    @Test fun languageSwitchOwnsThePreeditUntilTheFirstReply() {
        for (result in CommitTextResult.entries) {
            val editor = Editor().apply { outcome = result }
            input(editor).use { controller ->
                controller.handle(InputCommand.Text("ni"))
                editor.duringCommit = {
                    controller.refreshPersonalization()
                    controller.setLanguage(InputLanguage.ENGLISH)
                    controller.handle(InputCommand.Enter)
                    controller.handle(InputCommand.Backspace)
                }
                controller.switchLanguage()
                assertEquals(1, editor.commits)
                assertEquals(0, editor.deletes)
                assertEquals(0, editor.learning)
                assertEquals(0, editor.actions)
                assertEquals(if (result == CommitTextResult.ACCEPTED) InputLanguage.ENGLISH else InputLanguage.CHINESE,
                    controller.state.language)
                when (result) {
                    CommitTextResult.ACCEPTED -> assertFalse(controller.state.snapshot.isComposing)
                    CommitTextResult.REJECTED -> {
                        assertEquals("ni", controller.state.snapshot.rawInput)
                        controller.handle(InputCommand.Text("ma"))
                        assertEquals("ma", controller.state.snapshot.rawInput)
                    }
                    CommitTextResult.UNKNOWN -> {
                        assertEquals(result, controller.state.commitFailure)
                        controller.switchLanguage()
                        assertEquals(1, editor.commits)
                    }
                }
            }
        }
    }

    @Test fun subtypeChangeCannotResubmitThePreeditDuringCandidateCommit() {
        for (result in CommitTextResult.entries) {
            val editor = Editor().apply { outcome = result }
            input(editor).use { controller ->
                controller.handle(InputCommand.Text("ni"))
                editor.duringCommit = controller::switchLanguage
                controller.handle(InputCommand.SelectCandidate(0))
                assertEquals(1, editor.commits)
                assertEquals(InputLanguage.CHINESE, controller.state.language)
                assertEquals(result.takeUnless { it == CommitTextResult.ACCEPTED }, controller.state.commitFailure)
                assertEquals(if (result == CommitTextResult.ACCEPTED) 1 else 0, editor.learning)
            }
        }
    }

    @Test fun idleEngineCannotBeReplacedUntilTheEditReturns() {
        val editor = Editor()
        input(editor).use { controller ->
            val prepared = Engine()
            editor.duringCommit = {
                assertFalse(controller.reloadEngineIfIdle())
                assertFalse(controller.adoptPreparedEngine(PreparedInputEngine(
                    InputLanguage.CHINESE, null, null, controller.state.privacy, EngineSnapshot.Empty, prepared,
                )))
                assertTrue(prepared.closed)
            }
            controller.handle(InputCommand.Space)
            assertTrue(prepared.closed)
            assertTrue(controller.canAdoptPreparedEngine())
            assertTrue(controller.reloadEngineIfIdle())
        }
    }

    @Test fun privacyChangeDuringSwitchRetiresTheOldEditAndAllowsFreshInput() {
        val editor = Editor()
        input(editor).use { controller ->
            controller.handle(InputCommand.Text("ni"))
            editor.duringCommit = {
                assertTrue(controller.updatePrivacy(PrivacyConfiguration(incognitoMode = true)))
                controller.handle(InputCommand.Text("ma"))
            }
            controller.switchLanguage()
            assertEquals(1, editor.commits)
            assertFalse(controller.state.privacy.learningAllowed)
            assertEquals(InputLanguage.CHINESE, controller.state.language)
            assertEquals("ma", controller.state.snapshot.rawInput)
        }
    }

    @Test fun repeatedRejectionsNeverTurnRecoveryTextIntoAnEditorSpan() {
        for (ending in listOf("dismiss", "backspace", "cursor", "privacy", "close", "restart")) {
            val editor = Editor().apply { outcome = CommitTextResult.REJECTED }
            input(editor).use { controller ->
                controller.handle(InputCommand.Space)
                controller.recoverPendingCommit(controller.state, CommitRecoveryAction.RETRY)
                controller.handle(InputCommand.Enter)
                assertEquals(3, editor.commits)
                assertEquals(CommitTextResult.REJECTED, controller.state.commitFailure)
                when (ending) {
                    "dismiss" -> controller.recoverPendingCommit(controller.state, CommitRecoveryAction.DISMISS)
                    "backspace" -> controller.handle(InputCommand.Backspace)
                    "cursor" -> controller.finishCompositionForCursorMove()
                    "privacy" -> controller.updatePrivacy(PrivacyConfiguration(incognitoMode = true))
                    "close" -> controller.close()
                    "restart" -> controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
                }
                assertNull(controller.state.commitFailure)
                assertEquals(ending, 0, editor.spanEdits)
                assertEquals(0, editor.deletes)
            }
        }
    }

    @Test fun synchronousKeysCannotDriveTheEngineDuringRetry() {
        for (result in CommitTextResult.entries) {
            val editor = Editor().apply { outcome = CommitTextResult.REJECTED }
            input(editor).use { controller ->
                controller.handle(InputCommand.Text("ni"))
                controller.handle(InputCommand.SelectCandidate(0))
                val pending = controller.state
                assertEquals(CommitTextResult.REJECTED, pending.commitFailure)
                editor.outcome = result
                editor.duringCommit = {
                    controller.refreshPersonalization()
                    controller.recoverPendingCommit(pending, CommitRecoveryAction.RETRY)
                    controller.handle(InputCommand.Space)
                    assertSame(pending, controller.state)
                }
                controller.recoverPendingCommit(pending, CommitRecoveryAction.RETRY)
                assertEquals(2, editor.commits)
                assertEquals(result.takeUnless { it == CommitTextResult.ACCEPTED }, controller.state.commitFailure)
                assertEquals(if (result == CommitTextResult.ACCEPTED) 1 else 0, editor.learning)
                controller.recoverPendingCommit(controller.state, CommitRecoveryAction.DISMISS)
                assertEquals(if (result == CommitTextResult.ACCEPTED) 1 else 2, editor.spanEdits)
            }
        }
    }

    @Test fun restartDuringRetryKeepsTheNewSessionEditable() {
        val editor = Editor().apply { outcome = CommitTextResult.REJECTED }
        input(editor).use { controller ->
            controller.handle(InputCommand.Space)
            editor.duringCommit = { restartWithNewInput(controller) }
            controller.recoverPendingCommit(controller.state, CommitRecoveryAction.RETRY)
            assertNull(controller.state.commitFailure)
            assertEquals("ma", controller.state.snapshot.rawInput)
            assertEquals(1, editor.spanEdits)
            editor.outcome = CommitTextResult.ACCEPTED
            controller.handle(InputCommand.SelectCandidate(0))
            assertEquals(3, editor.commits)
        }
    }

    @Test fun candidateDispatchCannotPublishOrLearnIntoARestartedSession() {
        for (result in CommitTextResult.entries) {
            val editor = Editor().apply { outcome = result }
            input(editor).use { controller ->
                controller.handle(InputCommand.Text("ni"))
                editor.duringCommit = { restartWithNewInput(controller) }
                controller.handle(InputCommand.SelectCandidate(0))
                assertEquals(1, editor.commits)
                assertEquals(0, editor.learning)
                assertNull(controller.state.commitFailure)
                assertEquals("ma", controller.state.snapshot.rawInput)
                controller.handle(InputCommand.SelectCandidate(0))
                assertEquals(2, editor.commits)
            }
        }
    }

    @Test fun closingDuringTheFirstWriteStopsTheRestOfACompoundKey() {
        for (command in listOf(InputCommand.PairedText("(", ")"), InputCommand.LiteralText("!"),
            InputCommand.Text("4"), InputCommand.Backspace)) {
            val editor = Editor()
            val controller = input(editor)
            controller.handle(InputCommand.Text("ni"))
            editor.duringCommit = controller::close
            controller.handle(command)
            assertEquals(1, editor.commits)
            assertEquals(0, editor.deletes)
            assertFalse(controller.state.snapshot.isComposing)
        }
    }

    @Test fun restartingDuringPreeditCannotBringBackOldCandidates() {
        val editor = Editor()
        input(editor).use { controller ->
            editor.duringPreedit = { restartWithNewInput(controller) }
            controller.handle(InputCommand.Text("ni"))
            assertEquals("ma", controller.state.snapshot.rawInput)
            assertEquals("ma", controller.state.snapshot.candidates.single().id)
        }
    }

    @Test fun delayedLearningRequiresTheSameEditButAllowsCandidateRefresh() {
        for (invalidate in listOf("refresh", "restart", "key", "dictation", "privacy", "close")) {
            val editor = object : Editor(), CommitConfirmingEditorConnection, PanelEditorConnection {
                var confirmation: (() -> Unit)? = null
                override fun commitTextWithConfirmation(text: String, onConfirmed: () -> Unit): CommitTextResult {
                    confirmation = onConfirmed
                    return commitTextResult(text)
                }
                override fun cancelPendingEditorWork() = Unit
                override fun commitPanelTextResult(text: String) = CommitTextResult.REJECTED
            }
            input(editor).use { controller ->
                controller.handle(InputCommand.Text("ni"))
                editor.duringCommit = controller::refreshPersonalization
                controller.handle(InputCommand.SelectCandidate(0))
                assertFalse(controller.state.snapshot.isComposing)
                val confirm = checkNotNull(editor.confirmation)
                when (invalidate) {
                    "refresh" -> controller.refreshPersonalization()
                    "restart" -> restartWithNewInput(controller)
                    "key" -> controller.handle(InputCommand.Text("ma"))
                    "dictation" -> assertEquals(CommitTextResult.REJECTED, controller.commitLocalDictation("后文"))
                    "privacy" -> controller.updatePrivacy(PrivacyConfiguration(incognitoMode = true))
                    "close" -> controller.close()
                }
                confirm()
                assertEquals(if (invalidate == "refresh") 1 else 0, editor.learning)
            }
        }
    }

    @Test fun rejectedEditorActionAfterRebindingCannotSendEnterToTheNewField() {
        val editor = Editor()
        input(editor).use { controller ->
            editor.duringAction = { restartWithNewInput(controller) }
            controller.handle(InputCommand.Enter)
            assertEquals(1, editor.actions)
            assertEquals(0, editor.enters)
            assertEquals("ma", controller.state.snapshot.rawInput)
        }
    }

    @Test fun lateKeysPrivacyAndWarmupCannotReviveAClosedController() {
        val editor = Editor()
        val controller = input(editor)
        val late = Engine()
        val prepared = PreparedInputEngine(InputLanguage.CHINESE, null, null,
            controller.state.privacy, EngineSnapshot.Empty, late)
        controller.close()
        val closed = controller.state
        controller.handle(InputCommand.Text("x"))
        controller.handle(InputCommand.Backspace)
        controller.switchLanguage()
        assertEquals(0, editor.commits)
        assertEquals(0, editor.deletes)
        assertFalse(controller.updatePrivacy(PrivacyConfiguration()))
        assertFalse(controller.reloadEngineIfIdle())
        assertFalse(controller.adoptPreparedEngine(prepared))
        assertTrue(late.closed)
        assertSame(closed, controller.state)
        restartWithNewInput(controller)
        assertEquals("ma", controller.state.snapshot.rawInput)
        controller.close()
    }

    private fun restartWithNewInput(controller: InputSessionController) {
        controller.start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ma"))
    }

    private fun info() = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH
    }

    private fun input(editor: Editor) = InputSessionController(editor, { Engine() }, editor).apply {
        start(info(), InputLanguage.CHINESE, PrivacyConfiguration())
    }

    private class Engine : InputEngine {
        override val descriptor = EngineDescriptor("fixture", "Fixture", "1", setOf(InputLanguage.CHINESE))
        override var snapshot = EngineSnapshot.Empty
        var closed = false
        override fun start(context: EditorContext) = reset()
        override fun handle(key: EngineKey): EngineUpdate {
            if (key == EngineKey.Backspace && snapshot.rawInput.length == 1) return EngineUpdate(reset())
            if (key == EngineKey.Space) return EngineUpdate(reset(), committedText = " ")
            if (key !is EngineKey.Character || key.text == "4") return EngineUpdate(snapshot, consumed = false)
            snapshot = EngineSnapshot(key.text, key.text, listOf(Candidate(key.text, "字")))
            return EngineUpdate(snapshot)
        }
        override fun selectCandidate(index: Int) = EngineUpdate(reset(), committedText = "字")
        override fun changePage(direction: PageDirection) = EngineUpdate(snapshot, consumed = false)
        override fun reset(): EngineSnapshot { snapshot = EngineSnapshot.Empty; return snapshot }
        override fun close() { closed = true }
    }

    private open class Editor : EditorConnection, PersonalizationStore {
        var duringCommit: (() -> Unit)? = null
        var duringPreedit: (() -> Unit)? = null
        var duringAction: (() -> Unit)? = null
        var duringDelete: (() -> Unit)? = null
        var outcome = CommitTextResult.ACCEPTED
        var commits = 0
        var deletes = 0
        var learning = 0
        var actions = 0
        var enters = 0
        var spanEdits = 0
        override fun setComposingText(text: String) {
            spanEdits++
            val action = duringPreedit
            duringPreedit = null
            action?.invoke()
        }
        override fun clearComposingText(): Boolean { spanEdits++; return true }
        override fun finishComposingText() { spanEdits++ }
        override fun commitText(text: String) = commitTextResult(text) == CommitTextResult.ACCEPTED
        override fun commitTextResult(text: String): CommitTextResult {
            commits++
            val action = duringCommit
            duringCommit = null
            action?.invoke()
            return outcome
        }
        override fun commitPairedTextResult(text: String, cursorOffset: Int) = commitTextResult(text)
        override fun deleteBeforeCursor() {
            deletes++
            val action = duringDelete
            duringDelete = null
            action?.invoke()
        }
        override fun performEditorAction(actionId: Int): Boolean {
            actions++
            duringAction?.invoke()
            return false
        }
        override fun sendEnterKey() { enters++ }
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) { learning++ }
        override fun recordUse(id: String, learningAllowed: Boolean) { learning++ }
    }
}
