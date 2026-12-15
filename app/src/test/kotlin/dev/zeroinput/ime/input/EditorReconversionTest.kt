package dev.zeroinput.ime.input

import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import dev.zeroinput.ime.core.CommitTextResult
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EditorReconversionTest {
    @Test fun nestedCommitKeepsItsOwnConfirmationEvenWhenTheOuterBatchThrows() {
        var confirmations = 0
        lateinit var editor: AndroidEditorConnection
        val host = object : Host() {
            override fun endBatchEdit(): Boolean {
                super.endBatchEdit()
                assertEquals(CommitTextResult.ACCEPTED, editor.commitTextWithConfirmation("ab") { confirmations++ })
                throw IllegalStateException()
            }
        }
        editor = prepared(host)
        assertFalse(editor.reopenCommittedText("x"))
        assertEquals(1, host.ends)
        assertEquals(0, confirmations)
        editor.updateSelection(3, 3, previousStart = 1, previousEnd = 1)
        editor.updateSelection(3, 3, previousStart = 1, previousEnd = 1)
        assertEquals(1, confirmations)
    }

    @Test fun newCommitWhileCheckingTextRetainsItsOwnReconversionRange() {
        lateinit var editor: AndroidEditorConnection
        var first = true
        val host = object : Host() {
            override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence {
                if (!first) return "y"
                first = false
                assertTrue(editor.commitText("y"))
                editor.updateSelection(2, 2, previousStart = 1, previousEnd = 1)
                return "x"
            }
        }
        editor = prepared(host)
        assertFalse(editor.reopenCommittedText("x"))
        assertTrue(host.regions.isEmpty())
        assertTrue(editor.reopenCommittedText("y"))
        assertEquals(listOf(1 to 2), host.regions)
        assertEquals(2, host.ends)
    }

    @Test fun matchingSynchronousAcknowledgementDoesNotRevokeReconversion() {
        lateinit var editor: AndroidEditorConnection
        val host = object : Host() {
            override fun setComposingRegion(start: Int, end: Int): Boolean {
                assertEquals(CursorUpdate.ACKNOWLEDGED, editor.updateSelection(end, end, start, end, end, end))
                return super.setComposingRegion(start, end)
            }
        }
        editor = prepared(host)
        assertTrue(editor.reopenCommittedText("x"))
        assertFalse(editor.reopenCommittedText("x"))
        assertEquals(listOf(0 to 1), host.regions)
        assertEquals(1, host.ends)
    }

    @Test fun detachedResultIsDiscardedBeforeTheFirstCharacterIsRead() {
        var bound = true
        val host = object : Host() {
            override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence {
                bound = false
                return object : CharSequence by "x" {
                    override val length: Int get() = throw AssertionError("Stale editor reply accessed")
                    override fun toString(): String = throw AssertionError("Stale editor reply copied")
                }
            }
        }
        val editor = prepared(host) { bound }
        assertFalse(editor.reopenCommittedText("x"))
        assertTrue(host.regions.isEmpty())
        assertEquals(1, host.ends)
    }

    @Test fun cancellationDuringCharacterAccessStopsComparisonAndBalancesTheBatch() {
        lateinit var editor: AndroidEditorConnection
        val host = object : Host() {
            override fun getTextBeforeCursor(length: Int, flags: Int) = object : CharSequence by "xy" {
                override fun get(index: Int): Char {
                    assertEquals(0, index)
                    editor.cancelPendingEditorWork()
                    return 'x'
                }
            }
        }
        editor = AndroidEditorConnection(0, 0) { host }
        assertTrue(editor.commitText("xy"))
        editor.updateSelection(2, 2, previousStart = 0, previousEnd = 0)
        assertFalse(editor.reopenCommittedText("xy"))
        assertTrue(host.regions.isEmpty())
        assertEquals(1, host.ends)
    }

    @Test fun exactMaximumIsComparedWithoutMaterializingTheHostReply() {
        val text = "x".repeat(128)
        val host = object : Host() {
            override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence {
                assertEquals(128, length)
                return object : CharSequence by text {
                    override fun toString(): String = throw AssertionError("Unnecessary copy")
                }
            }
        }
        val editor = AndroidEditorConnection(0, 0) { host }
        assertTrue(editor.commitText(text))
        editor.updateSelection(text.length, text.length)
        assertTrue(editor.reopenCommittedText(text))
        assertEquals(listOf(0 to 128), host.regions)
        assertEquals(1, host.ends)
    }

    private fun prepared(input: InputConnection, bound: () -> Boolean = { true }) =
        AndroidEditorConnection(0, 0) { input.takeIf { bound() } }.also {
            assertTrue(it.commitText("x"))
            it.updateSelection(1, 1, previousStart = 0, previousEnd = 0)
        }

    private open class Host : InputConnectionWrapper(null, false) {
        var ends = 0
        val regions = mutableListOf<Pair<Int, Int>>()
        override fun commitText(text: CharSequence?, newCursorPosition: Int) = true
        override fun beginBatchEdit() = true
        override fun endBatchEdit(): Boolean { ends++; return false }
        override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence = "x"
        override fun setComposingRegion(start: Int, end: Int): Boolean {
            regions.add(start to end)
            return true
        }
    }
}
