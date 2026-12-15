package dev.zeroinput.ime.input

import android.os.SystemClock
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.core.CommitTextResult
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditorCommitConfirmationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun cursorMoveWithoutPreviousOffsetsRejectsTheOldReceiptAndAcceptsTheCurrentOne() = onMain {
        val input = connection()
        val editor = AndroidEditorConnection(0, 0) { input }
        var confirmed = 0
        assertEquals(CursorUpdate.MOVED, editor.updateSelection(7, 7))
        assertEquals(CommitTextResult.ACCEPTED, editor.commitTextWithConfirmation("你好") { confirmed++ })
        assertEquals(CursorUpdate.IGNORED, editor.updateSelection(2, 2, previousStart = 0, previousEnd = 0))
        assertEquals(0, confirmed)
        assertEquals(CursorUpdate.ACKNOWLEDGED, editor.updateSelection(9, 9, previousStart = 7, previousEnd = 7))
        assertEquals(1, confirmed)
    }

    @Test fun preeditWithoutPreviousOffsetsCanAnchorTheNextFullyReportedCommit() = onMain {
        val input = connection()
        val editor = AndroidEditorConnection(4, 4) { input }
        var confirmed = 0
        editor.setComposingText("nihao")
        editor.updateSelection(9, 9, 4, 9)
        assertEquals(CommitTextResult.ACCEPTED, editor.commitTextWithConfirmation("你好") { confirmed++ })
        editor.updateSelection(6, 6, previousStart = 9, previousEnd = 9)
        assertEquals(1, confirmed)
    }

    @Test fun invalidComposingSpanCannotTurnACursorNotificationIntoAReceipt() = onMain {
        val input = connection()
        for ((start, end) in listOf(0 to -1, 0 to 0, 3 to 1, -1 to 2)) {
            val editor = AndroidEditorConnection(0, 0) { input }
            var confirmed = 0
            editor.updateSelection(2, 2, start, end, previousStart = 0, previousEnd = 0)
            assertEquals(CommitTextResult.ACCEPTED, editor.commitTextWithConfirmation("你好") { confirmed++ })
            val next = if (start < 0) 4 else start + 2
            editor.updateSelection(next, next, previousStart = 2, previousEnd = 2)
            assertEquals(0, confirmed)
        }
    }

    @Test fun missingPreviousOffsetsCannotConfirmEvenWhenADuplicateArrivesLater() = onMain {
        val input = connection()
        val editor = AndroidEditorConnection(0, 0) { input }
        var confirmed = 0
        editor.commitTextWithConfirmation("你好") { confirmed++ }
        editor.updateSelection(2, 2)
        editor.updateSelection(2, 2, previousStart = 0, previousEnd = 0)
        assertEquals(0, confirmed)
        editor.setComposingText("ni")
        editor.updateSelection(4, 4, 2, 4, previousStart = 2, previousEnd = 2)
        editor.commitTextWithConfirmation("你") { confirmed++ }
        editor.updateSelection(3, 3, previousStart = 4, previousEnd = 4)
        assertEquals(1, confirmed)
    }

    @Test fun dispatchWaitsForTheMatchingSelectionAndAcknowledgesItOnce() = onMain {
        val input = connection()
        val editor = AndroidEditorConnection(0, 0) { input }
        var confirmed = 0
        editor.setComposingText("ni")
        editor.updateSelection(2, 2, 0, 2, previousStart = 0, previousEnd = 0)
        assertEquals(CommitTextResult.ACCEPTED, editor.commitTextWithConfirmation("你好") { confirmed++ })
        assertEquals(0, confirmed)
        editor.updateSelection(2, 2, previousStart = 1, previousEnd = 1)
        assertEquals(0, confirmed)
        editor.updateSelection(2, 2, previousStart = 2, previousEnd = 2)
        editor.updateSelection(2, 2, previousStart = 2, previousEnd = 2)
        assertEquals(1, confirmed)
    }

    @Test fun synchronousSelectionWaitsForDispatchAndCannotOverrideRejection() = onMain {
        for (accepted in listOf(false, true)) {
            lateinit var editor: AndroidEditorConnection
            var confirmed = 0
            val input = connection {
                editor.updateSelection(2, 2, previousStart = 0, previousEnd = 0)
                assertEquals(0, confirmed)
                accepted
            }
            editor = AndroidEditorConnection(0, 0) { input }
            val result = if (accepted) CommitTextResult.ACCEPTED else CommitTextResult.REJECTED
            assertEquals(result, editor.commitTextWithConfirmation("你好") { confirmed++ })
            assertEquals(if (accepted) 1 else 0, confirmed)
        }
    }

    @Test fun revokedOrReboundLearningCannotUseALateSelection() = onMain {
        for (revoke in listOf<(Fixture) -> Unit>(
            { it.generation++ },
            { it.input = connection() },
            { it.editor.cancelPendingEditorWork() },
            { it.editor.setComposingText("a") },
        )) {
            val fixture = Fixture().apply { input = connection() }
            var confirmed = 0
            assertEquals(CommitTextResult.ACCEPTED, fixture.editor.commitTextWithConfirmation("你好") { confirmed++ })
            revoke(fixture)
            fixture.editor.updateSelection(2, 2, previousStart = 0, previousEnd = 0)
            assertEquals(0, confirmed)
            fixture.editor.cancelPendingEditorWork()
        }
    }

    @Test fun subtypeNotificationRevokesLearningButPreservesAnExplicitRejectionOnlyOnTheSameEdit() = onMain {
        for (change in listOf("accepted", "rejected", "rebound", "moved", "cancelled", "unknown")) {
            val fixture = Fixture()
            var confirmed = 0
            fixture.input = connection {
                fixture.editor.cancelForSubtypeChange()
                when (change) {
                    "rebound" -> fixture.input = connection()
                    "moved" -> fixture.editor.updateSelection(7, 7)
                    "cancelled" -> fixture.editor.cancelPendingEditorWork()
                    "unknown" -> throw IllegalStateException()
                }
                fixture.editor.cancelForSubtypeChange()
                change == "accepted"
            }
            val expected = when (change) {
                "accepted" -> CommitTextResult.ACCEPTED
                "rejected" -> CommitTextResult.REJECTED
                else -> CommitTextResult.UNKNOWN
            }
            assertEquals(change, expected, fixture.editor.commitTextWithConfirmation("你好") { confirmed++ })
            fixture.editor.updateSelection(2, 2, previousStart = 0, previousEnd = 0)
            assertEquals(0, confirmed)
        }
    }

    @Test fun missingReceiptExpiresWithoutChangingTheDispatchResult() {
        val fixture = Fixture()
        var confirmed = 0
        onMain {
            fixture.input = connection()
            assertEquals(CommitTextResult.ACCEPTED, fixture.editor.commitTextWithConfirmation("你好") { confirmed++ })
        }
        SystemClock.sleep(2_150)
        onMain {
            fixture.editor.updateSelection(2, 2, previousStart = 0, previousEnd = 0)
            assertEquals(0, confirmed)
        }
    }

    @Test fun lateReceiptFromAnOverlappingCommitCannotAuthorizeALaterEdit() = onMain {
        val input = connection()
        val editor = AndroidEditorConnection(0, 0) { input }
        var confirmed = 0
        editor.commitTextWithConfirmation("你好") { confirmed++ }
        editor.commitTextWithConfirmation("世界") { confirmed++ }
        editor.updateSelection(2, 2, previousStart = 0, previousEnd = 0)
        editor.commitTextWithConfirmation("公开") { confirmed++ }
        editor.updateSelection(4, 4, previousStart = 2, previousEnd = 2)
        assertEquals(0, confirmed)

        editor.setComposingText("nihao")
        editor.updateSelection(9, 9, 4, 9, previousStart = 4, previousEnd = 4)
        editor.commitTextWithConfirmation("你好") { confirmed++ }
        editor.updateSelection(6, 6, previousStart = 9, previousEnd = 9)
        assertEquals(1, confirmed)
    }

    private fun connection(commit: () -> Boolean = { true }): InputConnection =
        object : BaseInputConnection(View(instrumentation.targetContext), true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean = commit()
            override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? = error("Learning must not read editor text")
        }

    private fun onMain(block: () -> Unit) {
        var outcome: Result<Unit>? = null
        instrumentation.runOnMainSync { outcome = runCatching(block) }
        checkNotNull(outcome).getOrThrow()
    }

    private class Fixture {
        var input: InputConnection? = null
        var generation = 0L
        val editor = AndroidEditorConnection(0, 0, confirmationGeneration = { generation }) { input }
    }
}
