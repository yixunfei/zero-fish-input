package dev.zeroinput.ime.input

import android.app.Activity
import android.os.Handler
import android.os.Looper
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.PrivateDraftAction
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

    private fun withDraft(test: Fixture.() -> Unit) {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
            Fixture(activity).use { it.test() }
        } finally { owner.pause().stop().destroy() }
    }

    private class Fixture(activity: Activity) : AutoCloseable {
        val panel = ZeroInputView(activity)
        val messages = mutableListOf<Int>()
        val commits = mutableListOf<String>()
        var duringCommit: (() -> Unit)? = null
        var duringReset: (() -> Unit)? = null
        var accepted = true
        private val input = PrivateDraftInput(
            { (activity.application as ZeroInputApplication).graph }, Handler(Looper.getMainLooper()),
            { it.isPrivateDraftOpen }, { { value ->
                commits.add(value)
                val callback = duringCommit
                duringCommit = null
                callback?.invoke()
                accepted
            } }, { fail("Submit only must not save") }, { messages.add(it) },
        )

        init {
            activity.setContentView(panel)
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

        fun reopen() {
            panel.returnToKeyboard()
            panel.openPrivateDraft()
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
