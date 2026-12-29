package dev.zeroinput.ime.input

import android.text.InputType
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.EngineUpdate
import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PersonalSuggestion
import dev.zeroinput.engine.api.PersonalizationStore
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.core.CommitRecoveryAction
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionController
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorSessionLifecycleTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun synchronousSymbolCallbackDoesNotInsertThePairTwiceOrMoveTheCaretAgain() {
        var callback: (() -> Unit)? = null
        withEditor(2, 5, wrap = { connection ->
            object : InputConnectionWrapper(connection, false) {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    val accepted = super.commitText(text, newCursorPosition)
                    val action = callback
                    callback = null
                    action?.invoke()
                    return accepted
                }
            }
        }) { editor, _, _, input ->
            val pair = InputCommand.PairedText("(", ")")
            callback = { input.handle(pair) }
            input.handle(pair)
            assertNull(callback)
            assertTrue(editor.text.toString() == "前缀()后缀")
            assertEquals(3, editor.selectionStart)
            input.handle(InputCommand.LiteralText("!"))
            assertTrue(editor.text.toString() == "前缀(!)后缀")
        }
    }

    @Test fun languageCallbackDuringPreeditCannotReplaceNewLettersWithOldLetters() {
        for (language in InputLanguage.entries) {
            var callback: (() -> Unit)? = null
            withEditor(2, 5, wrap = { connection ->
                object : InputConnectionWrapper(connection, false) {
                    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        val accepted = super.setComposingText(text, newCursorPosition)
                        val action = callback
                        callback = null
                        action?.invoke()
                        return accepted
                    }
                }
            }) { editor, _, _, input ->
                input.setLanguage(language)
                input.handle(InputCommand.Text("n"))
                callback = input::switchLanguage
                input.handle(InputCommand.Text("i"))
                assertNull(callback)
                assertEquals(language, input.state.language)
                assertTrue(input.state.snapshot.rawInput == "ni")
                input.switchLanguage()
                assertTrue(editor.text.toString() == "前缀ni后缀")
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
            }
        }
    }

    @Test fun dictationAppendsToRawInputInOneEditWithoutClearingItOnRejection() {
        for (language in InputLanguage.entries) {
            var attempts = 0
            withEditor(2, 2, wrap = { connection ->
                object : InputConnectionWrapper(connection, false) {
                    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
                        ++attempts > 1 && super.commitText(text, newCursorPosition)
                }
            }) { editor, _, _, input ->
                input.setLanguage(language)
                val raw = if (language == InputLanguage.CHINESE) "ni" else "Hel"
                raw.forEach { input.handle(InputCommand.Text(it.toString())) }
                val before = input.state.snapshot
                assertEquals(CommitTextResult.REJECTED, input.commitLocalDictation("听写"))
                assertTrue(before == input.state.snapshot)
                assertTrue(editor.text.toString() == "前缀${raw}选中词后缀")
                assertEquals(2, BaseInputConnection.getComposingSpanStart(editor.text))
                assertEquals(CommitTextResult.ACCEPTED, input.commitLocalDictation("听写"))
                assertTrue(editor.text.toString() == "前缀${raw}听写选中词后缀")
                assertEquals(2, attempts)
                assertEquals(4 + raw.length, editor.selectionStart)
                assertEquals(editor.selectionStart, editor.selectionEnd)
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
                assertFalse(input.state.snapshot.isComposing)
            }
        }
    }

    @Test fun refreshingCandidatesDuringDictationDoesNotRepeatThePrefixOnTheNextKey() {
        for (language in InputLanguage.entries) {
            for (loseReply in listOf(false, true)) {
                var refresh: (() -> Unit)? = null
                var writes = 0
                withEditor(2, 2, wrap = { connection ->
                    object : InputConnectionWrapper(connection, false) {
                        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                            writes++
                            val accepted = super.commitText(text, newCursorPosition)
                            refresh?.invoke()
                            if (loseReply) throw IllegalStateException("Reply unavailable")
                            return accepted
                        }
                    }
                }) { editor, _, _, input ->
                    input.setLanguage(language)
                    val raw = if (language == InputLanguage.CHINESE) "ni" else "Hel"
                    raw.forEach { input.handle(InputCommand.Text(it.toString())) }
                    refresh = input::refreshPersonalization
                    assertEquals(if (loseReply) CommitTextResult.UNKNOWN else CommitTextResult.ACCEPTED,
                        input.commitLocalDictation("听写"))
                    input.handle(InputCommand.Text("m"))
                    assertTrue(editor.text.toString() == "前缀${raw}听写m选中词后缀")
                    assertEquals(4 + raw.length, BaseInputConnection.getComposingSpanStart(editor.text))
                    assertTrue(input.state.snapshot.rawInput == "m")
                    assertEquals(1, writes)
                }
            }
        }
    }

    @Test fun resettingAndClosingAnIdleSessionPreservesTheSelection() =
        checkSelection { input, _ -> input.reset() }

    @Test fun closingAnIdleSessionPreservesTheSelection() = checkSelection { _, _ -> }

    @Test fun retryWithoutPreeditNeverFinishesOrReplacesTheHostSelection() {
        for (loseReply in listOf(false, true)) {
            var attempts = 0
            var finishes = 0
            withEditor(5, 2, wrap = { host ->
                object : InputConnectionWrapper(host, false) {
                    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        if (++attempts == 2 && loseReply) error("Missing reply")
                        return false
                    }
                    override fun finishComposingText(): Boolean {
                        finishes++
                        return super.finishComposingText()
                    }
                }
            }) { editor, _, _, input ->
                input.setLanguage(InputLanguage.ENGLISH)
                input.handle(InputCommand.Space)
                input.recoverPendingCommit(input.state, CommitRecoveryAction.RETRY)
                assertEquals(if (loseReply) CommitTextResult.UNKNOWN else CommitTextResult.REJECTED,
                    input.state.commitFailure)
                if (loseReply) input.recoverPendingCommit(input.state, CommitRecoveryAction.DISMISS)
                else input.finishCompositionForCursorMove()
                assertEquals(2, attempts)
                assertEquals(0, finishes)
                assertNull(input.state.commitFailure)
                assertSelection(editor, 5, 2)
            }
        }
    }

    @Test fun spaceCallbackDuringRetryCannotAppendAnotherSpace() {
        var reenter: (() -> Unit)? = null
        var attempts = 0
        withEditor(2, 2, wrap = { host ->
            object : InputConnectionWrapper(host, false) {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (++attempts == 1) return false
                    val accepted = super.commitText(text, newCursorPosition)
                    val callback = reenter
                    reenter = null
                    callback?.invoke()
                    return accepted
                }
            }
        }) { editor, _, _, input ->
            input.setLanguage(InputLanguage.ENGLISH)
            input.handle(InputCommand.Text("x"))
            input.handle(InputCommand.Space)
            assertEquals(CommitTextResult.REJECTED, input.state.commitFailure)
            reenter = { input.handle(InputCommand.Space) }
            input.recoverPendingCommit(input.state, CommitRecoveryAction.RETRY)
            assertEquals(2, attempts)
            assertNull(input.state.commitFailure)
            assertEquals("前缀x 选中词后缀", editor.text.toString())
            input.handle(InputCommand.Text("y"))
            assertEquals("前缀x y选中词后缀", editor.text.toString())
        }
    }

    @Test fun switchingLanguagePreservesTheSelection() = checkSelection { input, _ -> input.switchLanguage() }

    @Test fun privacyTighteningPreservesTheSelection() = checkSelection { input, _ ->
        input.updatePrivacy(PrivacyConfiguration(incognitoMode = true))
    }

    @Test fun restartingPreservesTheSelection() = checkSelection { input, info ->
        input.start(info, InputLanguage.CHINESE, PrivacyConfiguration())
    }

    @Test fun closingAnIdlePasswordSessionPreservesTheSelection() =
        checkSelection(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) { _, _ -> }

    private fun checkSelection(
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        operation: (InputSessionController, EditorInfo) -> Unit,
    ) {
        for ((start, end) in listOf(2 to 5, 5 to 2)) {
            withEditor(start, end, inputType) { editor, info, _, input ->
                operation(input, info)
                assertSelection(editor, start, end)
                input.close()
                assertSelection(editor, start, end)
            }
        }
    }

    @Test fun resetStillClearsOnlyTheActivePreedit() = withEditor(2, 2) { editor, _, _, input ->
        input.handle(InputCommand.Text("n"))
        assertEquals(2, BaseInputConnection.getComposingSpanStart(editor.text))
        input.reset()
        assertSelection(editor, 2, 2)
        assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
    }

    @Test fun restartingDuringCommitKeepsTheNewPreeditEditable() {
        var restart: (() -> Unit)? = null
        var attempts = 0
        withEditor(2, 2, wrap = { connection ->
            object : InputConnectionWrapper(connection, false) {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    attempts++
                    val accepted = super.commitText(text, newCursorPosition)
                    val callback = restart
                    restart = null
                    callback?.invoke()
                    return accepted
                }
            }
        }) { editor, info, _, input ->
            input.handle(InputCommand.Text("n"))
            input.handle(InputCommand.Text("i"))
            val first = input.state.snapshot.candidates.first().text
            restart = {
                input.start(info, InputLanguage.CHINESE, PrivacyConfiguration())
                input.handle(InputCommand.Text("m"))
            }
            input.handle(InputCommand.PairedText("(", ")"))
            assertEquals(1, attempts)
            assertTrue(input.state.snapshot.rawInput == "m")
            assertTrue(editor.text.toString() == "前缀${first}m选中词后缀")
            input.reset()
            assertTrue(editor.text.toString() == "前缀${first}选中词后缀")
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
        }
    }

    @Test fun restartingDuringClearCannotFinishTheNewComposingSpan() {
        var restart: (() -> Unit)? = null
        withEditor(2, 2, wrap = { connection ->
            object : InputConnectionWrapper(connection, false) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    val accepted = super.setComposingText(text, newCursorPosition)
                    if (text.isNullOrEmpty()) {
                        val callback = restart
                        restart = null
                        callback?.invoke()
                    }
                    return accepted
                }
            }
        }) { editor, info, _, input ->
            input.handle(InputCommand.Text("n"))
            restart = {
                input.start(info, InputLanguage.CHINESE, PrivacyConfiguration())
                input.handle(InputCommand.Text("m"))
            }
            input.reset()
            assertTrue(input.state.snapshot.rawInput == "m")
            assertEquals(2, BaseInputConnection.getComposingSpanStart(editor.text))
            input.reset()
            assertSelection(editor, 2, 2)
        }
    }

    @Test fun rejectedFlushAfterEngineClearKeepsTheEditorSpanUntilRetryOrCancel() {
        for (retry in listOf(false, true)) {
            var attempts = 0
            withEditor(2, 2, wrap = { connection ->
                object : InputConnectionWrapper(connection, false) {
                    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
                        ++attempts > 1 && super.commitText(text, newCursorPosition)
                }
            }, wrapEngine = { engine ->
                object : InputEngine by engine {
                    override fun handle(key: EngineKey) = if (key == EngineKey.Character("¥")) {
                        EngineUpdate(engine.reset(), consumed = false)
                    } else engine.handle(key)
                }
            }) { editor, _, _, input ->
                input.handle(InputCommand.Text("n"))
                input.handle(InputCommand.Text("¥"))
                input.handle(InputCommand.Text("x"))
                assertEquals(CommitTextResult.REJECTED, input.state.commitFailure)
                assertEquals("前缀n选中词后缀", editor.text.toString())
                assertEquals(2, BaseInputConnection.getComposingSpanStart(editor.text))
                assertEquals(3, BaseInputConnection.getComposingSpanEnd(editor.text))
                if (retry) {
                    input.recoverPendingCommit(input.state, CommitRecoveryAction.RETRY)
                    assertEquals("前缀n选中词后缀", editor.text.toString())
                    assertEquals(3, editor.selectionStart)
                    assertEquals(3, editor.selectionEnd)
                    assertEquals(2, attempts)
                } else {
                    input.handle(InputCommand.Backspace)
                    assertSelection(editor, 2, 2)
                    assertEquals(1, attempts)
                }
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
                assertFalse(input.state.snapshot.isComposing)
            }
        }
    }

    @Test fun delayedPreeditReportsAfterARefusedLanguageSwitchKeepTheWordEditable() {
        for (language in InputLanguage.entries) {
            withEditor(2, 2, wrap = { connection ->
                object : InputConnectionWrapper(connection, false) {
                    override fun commitText(text: CharSequence?, newCursorPosition: Int) = false
                }
            }) { editor, _, adapter, input ->
                input.setLanguage(language)
                input.handle(InputCommand.Text("n"))
                input.handle(InputCommand.Text("i"))
                input.switchLanguage()
                assertEquals(language, input.state.language)
                assertEquals(CommitTextResult.REJECTED, input.state.directCommitFailure)
                for (end in 3..4) {
                    val update = adapter.updateSelection(end, end, 2, end, end - 1, end - 1)
                    if (update == CursorUpdate.MOVED) input.finishCompositionForCursorMove()
                    assertEquals("ni", input.state.snapshot.rawInput)
                }
                input.handle(InputCommand.Backspace)
                assertEquals("n", input.state.snapshot.rawInput)
                assertEquals("前缀n选中词后缀", editor.text.toString())
                input.handle(InputCommand.Backspace)
                assertSelection(editor, 2, 2)
            }
        }
    }

    @Test fun rejectedPreeditUpdateKeepsTheOlderSpanThroughItsDelayedReport() {
        withEditor(2, 2, wrap = { connection ->
            object : InputConnectionWrapper(connection, false) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int) =
                    text != "ni" && super.setComposingText(text, newCursorPosition)
            }
        }) { editor, _, adapter, input ->
            input.handle(InputCommand.Text("n"))
            input.handle(InputCommand.Text("i"))
            assertEquals(CursorUpdate.ACKNOWLEDGED, adapter.updateSelection(3, 3, 2, 3, 2, 2))
            input.reset()
            assertSelection(editor, 2, 2)
        }
    }

    @Test fun subtypeDuringARefusedUpdateAllowsClearingOnlyTheEarlierSpan() {
        for (language in InputLanguage.entries) {
            lateinit var subtypeChanged: () -> Unit
            withEditor(2, 2, wrap = { connection ->
                object : InputConnectionWrapper(connection, false) {
                    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        if (text != "ni") return super.setComposingText(text, newCursorPosition)
                        subtypeChanged()
                        return false
                    }
                }
            }) { editor, _, adapter, input ->
                subtypeChanged = adapter::cancelForSubtypeChange
                input.setLanguage(language)
                input.handle(InputCommand.Text("n"))
                input.handle(InputCommand.Text("i"))
                assertTrue(input.state.snapshot.rawInput == "ni")
                assertTrue(editor.text.toString() == "前缀n选中词后缀")
                input.reset()
                assertSelection(editor, 2, 2)
                assertEquals(-1, BaseInputConnection.getComposingSpanStart(editor.text))
            }
        }
    }

    @Test fun refusedPreeditCannotAuthorizeReplacingTheSelection() {
        for (throws in listOf(false, true)) {
            withEditor(5, 2, wrap = { connection ->
                object : InputConnectionWrapper(connection, false) {
                    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        if (text.isNullOrEmpty()) return super.setComposingText(text, newCursorPosition)
                        if (throws) throw IllegalStateException("Editor unavailable")
                        return false
                    }
                }
            }) { editor, _, _, input ->
                input.handle(InputCommand.Text("n"))
                assertTrue(input.state.snapshot.isComposing)
                assertSelection(editor, 5, 2)
                input.reset()
                assertSelection(editor, 5, 2)
            }
        }
    }

    @Test fun reportedExternalSelectionSurvivesResetBeforeCursorHandlingCompletes() =
        withEditor(2, 2) { editor, _, adapter, input ->
            input.handle(InputCommand.Text("n"))
            assertEquals(CursorUpdate.ACKNOWLEDGED, adapter.updateSelection(3, 3, 2, 3, 2, 2))
            BaseInputConnection.removeComposingSpans(editor.text)
            editor.setSelection(3, 6)
            assertEquals(CursorUpdate.MOVED, adapter.updateSelection(3, 6, previousStart = 3, previousEnd = 3))
            input.reset()
            assertEquals("前缀n选中词后缀", editor.text.toString())
            assertEquals(3, editor.selectionStart)
            assertEquals(6, editor.selectionEnd)
        }

    @Test fun idleCleanupRevokesLateCommitConfirmation() {
        for (operation in listOf<InputSessionController.() -> Unit>({ reset() }, { close() }, { switchLanguage() },
            { updatePrivacy(PrivacyConfiguration(incognitoMode = true)) })) {
            withEditor(2, 2) { _, _, adapter, input ->
                var confirmed = false
                assertEquals(CommitTextResult.ACCEPTED, adapter.commitTextWithConfirmation("词") { confirmed = true })
                input.operation()
                adapter.updateSelection(3, 3, previousStart = 2, previousEnd = 2)
                assertFalse(confirmed)
            }
        }
    }

    private fun assertSelection(editor: EditText, start: Int, end: Int) {
        assertEquals("前缀选中词后缀", editor.text.toString())
        assertEquals(start, editor.selectionStart)
        assertEquals(end, editor.selectionEnd)
    }

    private fun withEditor(
        start: Int, end: Int, inputType: Int = InputType.TYPE_CLASS_TEXT,
        wrap: (InputConnection) -> InputConnection = { it },
        wrapEngine: (InputEngine) -> InputEngine = { it },
        test: (EditText, EditorInfo, AndroidEditorConnection, InputSessionController) -> Unit,
    ) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync {
            result = runCatching {
                val context = instrumentation.targetContext
                val graph = (context.applicationContext as ZeroInputApplication).graph
                val editor = EditText(context).apply {
                    this.inputType = inputType
                    setText("前缀选中词后缀")
                    setSelection(start, end)
                }
                val info = EditorInfo()
                val connection = wrap(checkNotNull(editor.onCreateInputConnection(info)))
                val adapter = AndroidEditorConnection(start, end) { connection }
                InputSessionController(adapter, { wrapEngine(graph.createImmediateEngine(it)) }, EmptyPersonalization).use { input ->
                    input.start(info, InputLanguage.CHINESE, PrivacyConfiguration())
                    test(editor, info, adapter, input)
                }
            }
        }
        checkNotNull(result).getOrThrow()
    }

    private object EmptyPersonalization : PersonalizationStore {
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }
}
