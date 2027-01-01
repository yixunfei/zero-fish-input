package dev.zeroinput.ime.input

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.BaseInputConnection
import android.widget.TextView
import androidx.core.view.descendants
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.PrivateDraftAction
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PrivateDraftCompletionTest {
    @Test fun duplicateSubtypeRetainsTheCommittedPrefixAndCurrentSpellingOnlyWhileTheDraftIsValid() = withDraft {
        input.type(KeyboardAction.Text("a"))
        assertTrue(input.retainOnRepeatedSubtype(panel))
        assertTrue(input.retainOnRepeatedSubtype(panel))
        submit()
        assertTrue(commits == listOf("firsta"))
        assertFalse(input.retainOnRepeatedSubtype(panel))
        reopen()
        input.invalidate()
        assertFalse(input.retainOnRepeatedSubtype(panel))
    }

    @Test fun maskedDraftRequiresCorrectionAfterARejectedPairAndAnAcceptedDigit() = withDraft {
        startFresh()
        val prefix = "a".repeat(dev.zeroinput.userdata.SecureClipboardVault.MAX_VALUE_LENGTH - 1)
        input.type(KeyboardAction.LiteralText(prefix))
        input.type(KeyboardAction.PairedText("(", ")"))
        input.type(KeyboardAction.Text("1"))
        messages.clear()
        submit()
        assertTrue(commits.isEmpty())
        assertTrue(panel.isPrivateDraftOpen)
        assertEquals(listOf(R.string.draft_rejected_edit), messages)
        assertNull(input.copyForEncryption())
        input.type(KeyboardAction.Backspace)
        submit()
        assertTrue(commits == listOf(prefix))
    }

    @Test fun blankDraftCannotFinishMaskedOrRevealedAndSurroundingSpacesArePreserved() = withDraft {
        startFresh()
        val commands = listOf(UiR.string.private_draft_save_close, UiR.string.private_draft_save_submit,
            UiR.string.private_draft_submit_only).map(::label)
        assertTrue(commands.none { it.isEnabled })
        input.type(KeyboardAction.LiteralText(" \n"))
        repeat(2) {
            assertTrue(commands.none { it.isEnabled })
            assertTrue(label(UiR.string.private_draft_blank).isShown)
            PrivateDraftAction.entries.forEach(input::finish)
            assertTrue(commits.isEmpty())
            assertTrue(panel.isPrivateDraftOpen)
            input.toggleVisibility()
        }
        input.type(KeyboardAction.LiteralText("a "))
        assertFalse(label(UiR.string.private_draft_blank).isShown)
        assertTrue(commands.all { it.isShown && it.isEnabled })
        label(UiR.string.private_draft_submit_only).performClick()
        assertTrue(commits == listOf(" \na "))
    }

    @Test fun activeSpellingCanFinishEvenWhenTheCommittedPrefixIsBlank() = withDraft {
        startFresh()
        input.type(KeyboardAction.Space)
        input.type(KeyboardAction.Text("a"))
        assertTrue(label(UiR.string.private_draft_submit_only).isEnabled)
        submit()
        assertTrue(commits == listOf(" a"))
    }

    @Test fun disablingCopyRemovesTheDuplicateActionAndKeepsDirectSubmit() = withDraft {
        val previous = settings.savePrivateDraftOnSubmit
        try {
            settings.savePrivateDraftOnSubmit = false
            reopen()
            val combined = label(UiR.string.private_draft_save_submit)
            assertFalse(combined.isShown)
            assertFalse(combined.isEnabled)
            combined.performClick()
            assertTrue(commits.isEmpty())
            assertTrue(label(UiR.string.private_draft_save_close).isShown)
            label(UiR.string.private_draft_submit_only).performClick()
            assertTrue(commits == listOf("second"))
            settings.savePrivateDraftOnSubmit = true
            reopen()
            assertTrue(combined.isShown && combined.isEnabled)
        } finally { settings.savePrivateDraftOnSubmit = previous }
    }

    @Test fun nestedSubmitOnlyCannotWriteTheSameDraftTwice() = withDraft {
        duringCommit = { submit() }
        submit()
        assertEquals(1, commits.size)
        assertFalse(panel.isPrivateDraftOpen)
        assertTrue(messages.isEmpty())
    }

    @Test fun acceptedWriteCannotDismissANewerDraftOnTheSameView() = withDraft {
        duringCommit = { reopen() }
        submit()
        assertTrue(panel.isPrivateDraftOpen)
        submit()
        assertTrue(commits == listOf("first", "second"))
    }

    @Test fun rejectedWriteCannotReportFailureToAReplacementDraft() = withDraft {
        accepted = false
        duringCommit = { reopen() }
        submit()
        assertTrue(messages.isEmpty())
        accepted = true
        submit()
        assertTrue(commits == listOf("first", "second"))
    }

    @Test fun editorResetCannotWipeTheDraftOpenedByItsCallback() = withDraft {
        duringReset = { reopen() }
        panel.returnToKeyboard()
        panel.openPrivateDraft()
        submit()
        assertTrue(commits == listOf("second"))
    }

    @Test fun anEditDuringCommitPreventsTheOldWriteFromClosingThePanel() = withDraft {
        duringCommit = { append() }
        submit()
        assertTrue(commits == listOf("first"))
        assertTrue(panel.isPrivateDraftOpen)
        assertTrue(messages.isEmpty())
    }

    @Test fun explicitRetryAfterRejectionKeepsTheOriginalDraft() = withDraft {
        accepted = false
        submit()
        assertTrue(panel.isPrivateDraftOpen)
        assertEquals(listOf(R.string.private_draft_commit_failed), messages)
        accepted = true
        submit()
        assertTrue(commits == listOf("first", "first"))
        assertFalse(panel.isPrivateDraftOpen)
    }

    @Test fun lostEditorReceiptAsksForVerificationAndNeverReplaysTheDraft() = withDraft {
        var applied = 0
        val platform = object : BaseInputConnection(panel, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                applied++
                error("Missing editor reply")
            }
        }
        val editor = AndroidEditorConnection { platform }
        commit = editor::commitPanelTextResult
        submit()
        assertEquals(1, applied)
        assertTrue(panel.isPrivateDraftOpen)
        assertEquals(listOf(R.string.private_draft_commit_uncertain), messages)
    }

    @Test fun savedDraftFeedbackDistinguishesAnExplicitRefusalFromAnUnknownEditorResult() {
        assertNull(privateDraftCommitMessage(CommitTextResult.ACCEPTED, saved = true))
        assertEquals(R.string.private_draft_saved_only, privateDraftCommitMessage(CommitTextResult.REJECTED, saved = true))
        assertEquals(R.string.private_draft_saved_uncertain, privateDraftCommitMessage(CommitTextResult.UNKNOWN, saved = true))
    }

    private fun withDraft(test: Fixture.() -> Unit) {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
            Fixture(activity).use { it.test() }
        } finally { owner.pause().stop().destroy() }
    }

    private class Fixture(activity: Activity) : AutoCloseable {
        val panel = ZeroInputView(activity)
        val settings = (activity.application as ZeroInputApplication).graph.settings
        val messages = mutableListOf<Int>()
        val commits = mutableListOf<String>()
        var duringCommit: (() -> Unit)? = null
        var duringReset: (() -> Unit)? = null
        var accepted = true
        var commit: (String) -> CommitTextResult = {
            if (accepted) CommitTextResult.ACCEPTED else CommitTextResult.REJECTED
        }
        val input = PrivateDraftInput(
            { (activity.application as ZeroInputApplication).graph }, Handler(Looper.getMainLooper()),
            { it.isPrivateDraftOpen }, { { value ->
                commits.add(value)
                val callback = duringCommit
                duringCommit = null
                callback?.invoke()
                commit(value)
            } }, { fail("Submit only must not save") }, { messages.add(it) },
        )

        init {
            activity.setContentView(panel)
            panel.onPrivateDraftFinished = input::finish
            panel.onPrivateDraftVisibilityChanged = { open ->
                if (!open) input.hide() else input.open(panel, InputLanguage.ENGLISH, ChineseInputOptions()) {
                    val callback = duringReset
                    duringReset = null
                    callback?.invoke()
                }
            }
            panel.openPrivateDraft()
            input.type(KeyboardAction.LiteralText("first"))
        }

        fun label(id: Int) = panel.descendants.filterIsInstance<TextView>()
            .single { it.text.toString() == panel.context.getString(id) }

        fun startFresh() {
            panel.returnToKeyboard()
            panel.openPrivateDraft()
        }

        fun reopen() {
            startFresh()
            append()
        }

        fun append() = input.type(KeyboardAction.LiteralText("second"))

        fun submit() = input.finish(PrivateDraftAction.SUBMIT_ONLY)

        override fun close() {
            input.close()
            panel.release()
        }
    }
}
