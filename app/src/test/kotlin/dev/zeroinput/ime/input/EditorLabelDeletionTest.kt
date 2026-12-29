package dev.zeroinput.ime.input

import android.view.KeyEvent
import android.view.inputmethod.InputConnectionWrapper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class EditorLabelDeletionTest {
    @Test fun aClippedLineFeedDelegatesOneGestureWithoutLeavingAHalfDeletedLineBreak() {
        for (cursor in listOf(-1, 2)) {
            val input = Fixture("\n", accepted = false)
            AndroidEditorConnection(cursor, cursor) { input }.deleteBeforeCursor()
            assertEquals(listOf(KeyEvent.ACTION_DOWN), input.keys)
            assertTrue(input.deletes.isEmpty())
        }
        for (text in listOf("\r\n", "\n")) {
            val input = Fixture(text)
            AndroidEditorConnection(text.length, text.length) { input }.deleteBeforeCursor()
            assertEquals(listOf(text.length), input.deletes)
            assertTrue(input.keys.isEmpty())
        }
    }

    @Test fun conflictingCompositionCannotAuthorizeDirectDeletionEvenIfTheKeyIsRejected() {
        for ((start, end) in listOf(1 to 3, -1 to 3, 1 to -1, 3 to 1, 2 to 2)) {
            val input = Fixture("abc", accepted = false)
            val adapter = AndroidEditorConnection(5, 5) { input }
            adapter.updateSelection(5, 5, start, end, 5, 5)
            repeat(2) { adapter.deleteBeforeCursor() }
            assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_DOWN), input.keys)
            assertEquals(0, input.reads)
            assertTrue(input.deletes.isEmpty())
            adapter.updateSelection(5, 5)
            adapter.deleteBeforeCursor()
            assertEquals(listOf(1), input.deletes)
        }
    }

    @Test fun selectionAndCompositionMustMatchExactlyForEmptyReplacement() {
        for ((start, end) in listOf(4 to 6, 6 to 4)) {
            for (span in listOf(1 to 3, 4 to 5, 3 to 6, 4 to 6)) {
                val input = Fixture("abc")
                val adapter = AndroidEditorConnection(start, end) { input }
                adapter.updateSelection(start, end, span.first, span.second, start, end)
                adapter.deleteBeforeCursor()
                val matches = span == (4 to 6)
                assertEquals(if (matches) 1 else 0, input.commits)
                assertEquals(if (matches) emptyList() else listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), input.keys)
                assertTrue(input.deletes.isEmpty())
                assertEquals(0, input.reads)
            }
        }
    }

    @Test fun clippedJoinerCannotAuthorizeDeletingOnlyTheLastPartOfAnEmoji() {
        for (suffix in listOf("\u200D🚀", "\uDC69\u200D🚀", "🏿\u200D🚀", "\uFE0F\u200D🔥", "\u200D👩‍👧")) {
            for (cursor in listOf(-1, suffix.length + 3)) {
                val input = Fixture(suffix, accepted = false)
                AndroidEditorConnection(cursor, cursor) { input }.deleteBeforeCursor()
                assertEquals(listOf(KeyEvent.ACTION_DOWN), input.keys)
                assertTrue(input.deletes.isEmpty())
            }
        }
    }

    @Test fun completeCharacterAfterAClippedEmojiIsStillDeletedDirectly() {
        val input = Fixture("\u200D🚀🙂")
        AndroidEditorConnection(8, 8) { input }.deleteBeforeCursor()
        assertEquals(listOf(2), input.deletes)
        assertTrue(input.keys.isEmpty())
    }

    @Test fun replyLongerThanTheAcknowledgedCursorIsNotInspectedOrUsedAsADeletionLength() {
        val inconsistent = object : CharSequence by "🙂" {
            override fun toString(): String = throw AssertionError("Unexpected copy")
        }
        val input = Fixture(inconsistent, accepted = false)
        AndroidEditorConnection(1, 1) { input }.deleteBeforeCursor()
        assertEquals(listOf(KeyEvent.ACTION_DOWN), input.keys)
        assertTrue(input.deletes.isEmpty())
    }

    @Test fun incompleteCursorTextCannotAuthorizeFallbackAfterTheHostDeclinesDelete() {
        for ((index, value) in listOf("", "\uDE42", "\uDE42\uFE0F", "x\uD83D", "\u0301", "🏿").withIndex()) {
            val input = Fixture(value, accepted = false)
            AndroidEditorConnection(4, 4) { input }.deleteBeforeCursor()
            assertEquals("case $index", listOf(KeyEvent.ACTION_DOWN), input.keys)
            assertTrue(input.deletes.isEmpty())
        }
    }

    @Test fun clippedPrefixDoesNotPreventDeletionOfACompleteTrailingCharacter() {
        val input = Fixture("\uDE42x")
        AndroidEditorConnection(4, 4) { input }.deleteBeforeCursor()
        assertEquals(listOf(1), input.deletes)
        assertTrue(input.keys.isEmpty())
    }

    @Test fun sensitiveBackspaceOnlyDispatchesOneDeleteGesture() {
        val keys = ArrayList<Int>()
        val input = object : InputConnectionWrapper(null, false) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = throw AssertionError("Unexpected read")
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                assertEquals(KeyEvent.KEYCODE_DEL, event.keyCode)
                keys += event.action
                return true
            }
        }
        AndroidEditorConnection { input }.deleteWithoutReading()
        assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), keys)
    }

    @Test fun changedConnectionAfterReadReceivesNoDeletion() {
        val next = Fixture("new[文字]")
        var current: android.view.inputmethod.InputConnection? = null
        var deleted = false
        val old = object : InputConnectionWrapper(null, false) {
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence {
                current = next
                return "old[文字]"
            }
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean { deleted = true; return true }
            override fun sendKeyEvent(event: KeyEvent): Boolean { deleted = true; return true }
        }
        current = old
        AndroidEditorConnection { current }.deleteBeforeCursor()
        assertFalse(deleted)
        assertTrue(next.keys.isEmpty())
        assertTrue(next.deletes.isEmpty())
    }

    @Test fun customLabelsGiveTheHostOneDeleteGestureWithoutGuessingTheirLength() {
        for (text in listOf("a[微笑]", "a[doge]", "a:smile:", "a/:smile")) {
            val connection = Fixture(text)
            AndroidEditorConnection { connection }.deleteBeforeCursor()
            assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), connection.keys)
            assertTrue(connection.deletes.isEmpty())
        }
    }

    @Test fun rejectedHostGestureFallsBackToOnlyOneCharacterAndExceptionsNeverReplay() {
        val rejected = Fixture("a[文字]", false)
        AndroidEditorConnection { rejected }.deleteBeforeCursor()
        assertEquals(listOf(1), rejected.deletes)
        val uncertain = Fixture("a[文字]", throws = true)
        AndroidEditorConnection { uncertain }.deleteBeforeCursor()
        assertTrue(uncertain.deletes.isEmpty())
        assertEquals(1, uncertain.keys.size)
    }

    @Test fun oversizedCursorResultIsNotInspectedAndDelegatesOnlyOneGesture() {
        val oversized = object : CharSequence by "x".repeat(UnicodeDeletionBoundary.LOOKBEHIND_LIMIT + 1) {
            override fun toString(): String = throw AssertionError("Unexpected copy")
        }
        for (accepted in listOf(true, false)) {
            val input = Fixture(oversized, accepted)
            AndroidEditorConnection { input }.deleteBeforeCursor()
            val expected = if (accepted) listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP) else listOf(KeyEvent.ACTION_DOWN)
            assertEquals(expected, input.keys)
            assertTrue(input.deletes.isEmpty())
        }
    }

    @Test fun anUnusableCursorResultCannotCrashOrReplayBackspace() {
        val unavailable = object : CharSequence by "x" {
            override val length: Int get() = throw IllegalStateException()
        }
        val input = Fixture(unavailable)
        AndroidEditorConnection { input }.deleteBeforeCursor()
        assertTrue(input.keys.isEmpty())
        assertTrue(input.deletes.isEmpty())
    }

    @Test fun editorChangeDuringBoundaryCalculationCancelsDeletion() {
        val next = Fixture("y")
        lateinit var current: Fixture
        val value = object : CharSequence by "x" {
            override fun toString(): String { current = next; return "x" }
        }
        val old = Fixture(value)
        current = old
        AndroidEditorConnection { current }.deleteBeforeCursor()
        assertSame(next, current)
        for (input in listOf(old, next)) {
            assertTrue(input.keys.isEmpty())
            assertTrue(input.deletes.isEmpty())
        }
    }

    private class Fixture(private val text: CharSequence, private val accepted: Boolean = true,
        private val throws: Boolean = false) : InputConnectionWrapper(null, false) {
        val keys = mutableListOf<Int>()
        val deletes = mutableListOf<Int>()
        var reads = 0
        var commits = 0
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            assertEquals("", text)
            commits++
            return true
        }
        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence {
            reads++
            assertEquals(UnicodeDeletionBoundary.LOOKBEHIND_LIMIT, n)
            return text
        }
        override fun sendKeyEvent(event: KeyEvent): Boolean {
            keys += event.action
            if (throws) throw IllegalStateException()
            return accepted
        }
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            deletes += beforeLength
            return true
        }
    }
}
