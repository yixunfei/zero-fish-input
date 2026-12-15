package dev.zeroinput.ime.input

import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.ui.KeyboardAction
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LocalDraftReentryTest {
    private var onRender: (() -> Unit)? = null
    private var preedit = ""

    private fun draft(): LocalDraftInput {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        return LocalDraftInput({ app.graph }, { false }, {}, { _, code, _ ->
            preedit = code
            val callback = onRender
            onRender = null
            callback?.invoke()
        }, maxChars = 32).apply { start(InputLanguage.ENGLISH) }
    }

    @Test fun replacingTextWithinTheSameSessionRevokesBothFormsOfSubmission() {
        draft().use { input ->
            val session = input.sessionRevision
            input.replaceCommittedText("one")
            onRender = { input.replaceCommittedText("two") }
            assertNull(input.submittedText())
            assertEquals(session, input.sessionRevision)
            assertEquals("two", input.submittedText())
            onRender = { input.replaceCommittedText("new") }
            assertNull(input.submittedChars())
            assertEquals("new", input.submittedText())
        }
    }

    @Test fun conversionStopsWhenRenderingStartsAnotherWord() {
        draft().use { input ->
            input.handle(KeyboardAction.Text("x"))
            onRender = { input.command(InputCommand.Text("y")) }
            assertNull(input.submittedText())
            assertEquals("y", preedit)
            assertEquals("x ", input.committedText())
            assertEquals("x y ", input.submittedText())
        }
    }

    @Test fun interruptedPreeditCannotAppendItsSuffixToAReplacement() {
        draft().use { input ->
            onRender = { input.replaceCommittedText("new") }
            assertFalse(input.appendPreedit("hello"))
            assertEquals("", preedit)
            assertEquals("new", input.submittedText())
        }
    }

    @Test fun clearingOrImportingDuringRenderRevokesOnlyTheInterruptedOperation() {
        draft().use { input ->
            input.replaceCommittedText("old")
            onRender = { input.clear() }
            assertNull(input.submittedText())
            assertEquals("", input.submittedText())
            onRender = { input.appendImported("!") }
            assertFalse(input.replaceCommittedText("new"))
            assertEquals("new!", input.submittedText())
            onRender = { input.handle(KeyboardAction.Backspace) }
            assertFalse(input.appendImported("?"))
            assertEquals("new!", input.submittedText())
        }
    }

    @Test fun displayRefreshAloneDoesNotCancelSubmission() {
        draft().use { input ->
            input.handle(KeyboardAction.Text("x"))
            onRender = input::refreshDisplay
            assertEquals("x ", input.submittedText())
        }
    }
}
