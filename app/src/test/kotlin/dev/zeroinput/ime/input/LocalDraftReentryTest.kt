package dev.zeroinput.ime.input

import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.EngineWarmupCoordinator
import dev.zeroinput.ime.EngineWarmupRequest
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.ui.DraftCaretUi
import dev.zeroinput.ime.ui.KeyboardAction
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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

    @Test fun automaticCompletionKeepsTheSelectedPrefixButEnterStillCommitsTheSpelling() {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        var state = InputSessionState()
        var caret = DraftCaretUi(0, 0)
        LocalDraftInput({ app.graph }, { false }, {}, { _, _, next -> state = next },
            maxChars = 8, renderCaret = { caret = it }).use { input ->
            fun selectPrefix(prefix: String = "") {
                input.start(InputLanguage.CHINESE)
                assertTrue(input.replaceCommittedText(prefix))
                "niv".forEach { input.handle(KeyboardAction.Text(it.toString())) }
                val index = state.snapshot.candidates.indexOfFirst { it.text == "呢" }
                assertTrue(index >= 0)
                input.command(InputCommand.SelectCandidate(index))
                assertTrue(state.snapshot.canUndoSelection)
                assertTrue(state.snapshot.candidates.isEmpty())
            }
            selectPrefix()
            assertEquals("呢v", input.submittedText())
            selectPrefix("A")
            input.handle(KeyboardAction.MoveDraftCaret(0, caret.revision))
            assertEquals(0, caret.offset)
            input.handle(KeyboardAction.LiteralText("B"))
            assertEquals("BA呢v", input.submittedText())
            selectPrefix()
            input.handle(KeyboardAction.Enter)
            assertEquals("niv", input.committedText())
            selectPrefix("A".repeat(7))
            assertNull(input.submittedChars())
            assertEquals("A".repeat(7), input.committedText())
            assertTrue(state.snapshot.canUndoSelection)
            assertEquals("呢v", state.snapshot.composition)
        }
    }

    private fun draft(): LocalDraftInput {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        return LocalDraftInput({ app.graph }, { false }, {}, { _, code, _ ->
            preedit = code
            val callback = onRender
            onRender = null
            callback?.invoke()
        }, maxChars = 32).apply { start(InputLanguage.ENGLISH) }
    }

    @Test fun closeDuringRestartCannotReopenTheRetiredDraft() {
        draft().use { input ->
            input.replaceCommittedText("old")
            onRender = input::close
            input.start(InputLanguage.ENGLISH)
            assertNull(input.sessionRevision)
            input.handle(KeyboardAction.LiteralText("!"))
            assertNull(input.submittedText())
            assertEquals(0, input.length)
        }
    }

    @Test fun restartDuringTheEmptyRenderKeepsTheNewSessionAndItsWord() {
        draft().use { input ->
            input.replaceCommittedText("old")
            var replacement: Long? = null
            onRender = {
                input.start(InputLanguage.ENGLISH)
                replacement = input.sessionRevision
                input.handle(KeyboardAction.Text("x"))
            }
            input.start(InputLanguage.ENGLISH)
            assertNotNull(replacement)
            assertEquals(replacement, input.sessionRevision)
            assertEquals("x", preedit)
            input.handle(KeyboardAction.Text("y"))
            assertEquals("xy", input.submittedText())
        }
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
            assertEquals("x", input.committedText())
            assertEquals("xy", input.submittedText())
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
            assertEquals("x", input.submittedText())
        }
    }

    @Test fun rejectedPreeditAtTheByteLimitStillRetiresLostPreparation() {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        var state = InputSessionState()
        var warnings = 0
        val executor = Executors.newSingleThreadExecutor()
        val coordinator = EngineWarmupCoordinator(executor, { null }, {})
        val input = LocalDraftInput({ app.graph }, { false }, {}, { _, _, next -> state = next },
            maxChars = 16, maxUtf8Bytes = 3, onLengthLimit = { warnings++ })
        try {
            input.start(InputLanguage.ENGLISH)
            assertTrue(input.replaceCommittedText("汉"))
            val request = EngineWarmupRequest(1, InputLanguage.ENGLISH, null, null, state.privacy)
            val ticket = checkNotNull(coordinator.request(request))
            executor.submit {}.get(5, TimeUnit.SECONDS)
            // Simulate a completed worker whose owner callback could not be delivered.
            val warmup = LocalDraftInput::class.java.getDeclaredField("warmup").apply { isAccessible = true }
            (warmup.get(input) as EngineWarmupCoordinator).close()
            warmup.set(input, coordinator)
            val pending = LocalDraftInput::class.java.getDeclaredField("pendingWarmup").apply { isAccessible = true }
            pending.set(input, ticket to request)

            assertFalse(input.appendPreedit("2"))

            assertEquals(1, warnings)
            assertEquals("汉", input.committedText())
            assertEquals(LocalDraftInput.SubmissionBlockReason.LENGTH_LIMIT, input.submissionBlockReason)
            assertNull("A rejected preedit must still process lost preparation", pending.get(input))
        } finally {
            input.close()
            coordinator.close()
            executor.shutdownNow()
        }
    }

    @Test fun fatalPreeditFailureEscapesAfterTheDraftHasRenderedItsState() {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        val failure = AssertionError("Public preedit failure")
        var failed = false
        var renderedAfterFailure = false
        LocalDraftInput({ app.graph }, { false }, {}, { _, _, _ ->
            if (failed) renderedAfterFailure = true
        }, maxChars = 16, maxUtf8Bytes = 3, onLengthLimit = { failed = true; throw failure }).use { input ->
            input.start(InputLanguage.ENGLISH)
            assertTrue(input.replaceCommittedText("汉"))
            assertSame(failure, assertThrows(AssertionError::class.java) { input.appendPreedit("2") })
            assertTrue(renderedAfterFailure)
            assertEquals("汉", input.committedText())
        }
    }

    @Test fun retiredTapDuringRenderCannotInterruptPreeditHandoffOrSubmission() {
        draft().use { input ->
            val stale = KeyboardAction.MoveDraftCaret(0, 0L)
            onRender = { input.handle(stale) }
            assertTrue(input.appendPreedit("hello"))
            assertEquals("hello", preedit)
            onRender = { input.handle(stale) }
            assertEquals("hello", input.submittedText())
            onRender = { input.handle(stale) }
            assertArrayEquals("hello".toCharArray(), input.submittedChars())
        }
    }
}
