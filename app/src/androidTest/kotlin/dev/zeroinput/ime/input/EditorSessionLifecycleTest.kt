package dev.zeroinput.ime.input

import android.text.InputType
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PersonalSuggestion
import dev.zeroinput.engine.api.PersonalizationStore
import dev.zeroinput.ime.ZeroInputApplication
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

    @Test fun resettingAndClosingAnIdleSessionPreservesTheSelection() =
        checkSelection { input, _ -> input.reset() }

    @Test fun closingAnIdleSessionPreservesTheSelection() = checkSelection { _, _ -> }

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
            assertFalse(adapter.updateSelection(3, 3, 2, 3, 2, 2))
            BaseInputConnection.removeComposingSpans(editor.text)
            editor.setSelection(3, 6)
            assertTrue(adapter.updateSelection(3, 6, previousStart = 3, previousEnd = 3))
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
                InputSessionController(adapter, graph::createImmediateEngine, EmptyPersonalization).use { input ->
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
