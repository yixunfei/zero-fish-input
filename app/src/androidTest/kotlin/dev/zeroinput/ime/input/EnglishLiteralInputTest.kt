package dev.zeroinput.ime.input

import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.*
import dev.zeroinput.engine.english.EnglishInputEngine
import dev.zeroinput.ime.core.CommitRecoveryAction
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionController
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.FutureTask

@RunWith(AndroidJUnit4::class)
class EnglishLiteralInputTest {
    @Test fun engineHandoffWaitsForTheOriginalSpellingToReachTheEditor() = withEditor(rejectFirst = true) { input, editor, _ ->
        assertTrue(input.canAdoptPreparedEngine())
        input.type("Hel")
        assertFalse(input.canAdoptPreparedEngine())
        input.handle(InputCommand.Space)
        assertEquals(CommitTextResult.REJECTED, input.state.commitFailure)
        assertFalse(input.canAdoptPreparedEngine())
        input.recoverPendingCommit(input.state, CommitRecoveryAction.RETRY)
        assertTrue(editor.text.toString() == "Hel ")
        assertTrue(input.canAdoptPreparedEngine())
    }

    @Test fun frequencyRefreshKeepsTheOriginalSpellingAheadOfCompletions() = withEditor { input, editor, store ->
        input.type("Hel")
        val original = input.state.snapshot.candidates.first().id
        store.ready = true
        input.refreshPersonalization()
        val snapshot = input.state.snapshot
        assertEquals(0, snapshot.highlightedIndex)
        assertEquals(original, snapshot.candidates.first().id)
        assertTrue(snapshot.candidates.take(3).map { it.text } == listOf("Hel", "Hello", "Helium"))
        input.handle(InputCommand.Backspace)
        input.type("l")
        input.handle(InputCommand.Space)
        assertTrue(editor.text.toString() == "Hel ")
    }

    @Test fun personalShortcutOnlyExpandsWhenSelected() = withEditor { input, editor, store ->
        store.ready = true
        input.type("Br")
        input.handle(InputCommand.Space)
        assertTrue(editor.text.toString() == "Br ")
        input.type("Br")
        val rows = input.state.snapshot.candidates
        val index = rows.indexOfFirst { it.id == "personal:signoff" }
        assertTrue(index > 0)
        input.handle(InputCommand.SelectCandidate(index, rows[index].id))
        assertTrue(editor.text.toString() == "Br Best regards")
    }

    @Test fun symbolsAndLanguageSwitchNeverInsertACompletion() = withEditor { input, editor, store ->
        store.ready = true
        input.type("Hel")
        input.handle(InputCommand.LiteralText("."))
        input.type("Hel")
        input.handle(InputCommand.PairedText("(", ")"))
        input.type("Hel")
        input.switchLanguage()
        assertTrue(editor.text.toString() == "Hel.Hel(Hel)")
        assertEquals(InputLanguage.CHINESE, input.state.language)
    }

    @Test fun anExplicitTapStillUsesThePromotedEngineCandidate() = withEditor { input, editor, store ->
        store.ready = true
        input.type("Hel")
        val rows = input.state.snapshot.candidates
        assertTrue(rows[1].text == "Hello")
        input.handle(InputCommand.SelectCandidate(1, rows[1].id))
        assertTrue(editor.text.toString() == "Hello ")
    }

    @Test fun browsingBeyondTheFirstWindowCannotReplaceTheTypedWord() = withEditor { input, editor, _ ->
        for (tap in listOf(false, true)) {
            input.type("h")
            repeat(7) { input.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT)) }
            val snapshot = input.state.snapshot
            assertTrue(snapshot.hasPreviousPage)
            assertEquals(0, snapshot.highlightedIndex)
            assertTrue(snapshot.candidates.first().text == "h")
            assertEquals(1, snapshot.candidates.count { it.text == "h" })
            if (tap) input.handle(InputCommand.SelectCandidate(0, snapshot.candidates.first().id))
            else input.handle(InputCommand.Space)
        }
        assertTrue(editor.text.toString() == "h h ")
        input.type("h")
        repeat(7) { input.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT)) }
        input.handle(InputCommand.LiteralText("."))
        assertTrue(editor.text.toString() == "h h h.")
    }

    @Test fun retryKeepsTheRejectedSpellingEvenIfSuggestionsChange() = withEditor(rejectFirst = true) { input, editor, store ->
        store.ready = true
        input.type("Br")
        input.handle(InputCommand.Space)
        assertEquals(CommitTextResult.REJECTED, input.state.commitFailure)
        assertTrue(editor.text.toString() == "Br")
        store.ready = false
        input.refreshPersonalization()
        input.recoverPendingCommit(input.state, CommitRecoveryAction.RETRY)
        assertNull(input.state.commitFailure)
        assertTrue(editor.text.toString() == "Br ")
    }

    @Test fun editorOptOutKeepsCandidatesHidden() = withEditor(noSuggestions = true) { input, editor, store ->
        store.ready = true
        input.type("Hel")
        input.refreshPersonalization()
        assertTrue(input.state.snapshot.candidates.isEmpty())
        assertEquals(0, store.reads)
        input.handle(InputCommand.Space)
        assertTrue(editor.text.toString() == "Hel ")
    }

    private fun InputSessionController.type(text: String) = text.forEach { handle(InputCommand.Text(it.toString())) }

    private fun withEditor(noSuggestions: Boolean = false, rejectFirst: Boolean = false,
        check: (InputSessionController, EditText, Store) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val task = FutureTask {
            val editor = EditText(instrumentation.targetContext).apply {
                inputType = InputType.TYPE_CLASS_TEXT or (if (noSuggestions) InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else 0)
            }
            val info = EditorInfo()
            val host = checkNotNull(editor.onCreateInputConnection(info))
            val connection = if (!rejectFirst) host else object : InputConnectionWrapper(host, false) {
                var attempts = 0
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
                    ++attempts > 1 && super.commitText(text, newCursorPosition)
            }
            val words = listOf("helium", "hello") + (0..70).map { "ha" + ('a' + it / 26) + ('a' + it % 26) }
            val store = Store()
            InputSessionController(AndroidEditorConnection(0, 0) { connection },
                { EnglishInputEngine(words) }, store).use { input ->
                input.start(info, InputLanguage.ENGLISH, PrivacyConfiguration())
                check(input, editor, store)
            }
        }
        instrumentation.runOnMainSync(task)
        task.get()
    }

    private class Store : PersonalFrequencyStore {
        var ready = false
        var reads = 0
        override fun frequenciesFor(words: List<String>, language: InputLanguage): Map<String, Int> {
            reads++
            return if (ready && "Hello" in words) mapOf("Hello" to 100) else emptyMap()
        }
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int): List<PersonalSuggestion> {
            reads++
            return if (ready && prefix == "Br") listOf(PersonalSuggestion("signoff", "Best regards", 100, prefix))
            else emptyList()
        }
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }
}
