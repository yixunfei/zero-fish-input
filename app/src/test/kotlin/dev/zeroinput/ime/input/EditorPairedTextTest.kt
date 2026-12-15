package dev.zeroinput.ime.input

import android.view.inputmethod.InputConnectionWrapper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EditorPairedTextTest {
    @Test fun unrepresentablePairEndNeverMovesTheCaretOrRepeatsTheCommit() {
        for (start in listOf(Int.MAX_VALUE, Int.MAX_VALUE - 1)) {
            var writes = 0
            val connection = object : InputConnectionWrapper(null, false) {
                override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean { writes++; return true }
                override fun setSelection(start: Int, end: Int): Boolean = throw AssertionError("Unverified pair range")
            }
            val editor = AndroidEditorConnection(start, start) { connection }
            assertTrue(editor.commitPairedText("()", 1))
            assertEquals(1, writes)
        }
    }

    @Test fun acceptedTextIsReportedAsCommittedWhenCaretAdjustmentIsRejected() {
        val commits = mutableListOf<String?>()
        var invalidated = 0
        var writes = 0
        val connection = object : InputConnectionWrapper(null, false) {
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean { writes++; return true }
            override fun setSelection(start: Int, end: Int) = false
        }
        val editor = AndroidEditorConnection(0, 0, commits::add, { invalidated++ }) { connection }
        assertTrue(editor.commitPairedText("()", 1))
        assertEquals(1, writes)
        assertEquals(listOf("()"), commits)
        assertTrue(invalidated > 0)
    }
}
