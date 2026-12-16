package dev.zeroinput.ime.input

import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidEditorConnectionTest {
    @Test fun delayedCommitReportCannotRedirectBackspaceBeforeANewerUnreportedPreedit() = onMain {
        for (initial in listOf(-1, 3)) for (timing in listOf("before", "during", "after")) {
            for (clear in listOf(false, true)) checkDelayedCommit(initial, timing, clear)
        }
    }

    @Test fun longPreeditBurstCannotLetAnOldCommitRedirectBackspace() = onMain {
        for (initial in listOf(3, -1)) for (timing in listOf("after", "during", "before")) {
            for (clear in listOf(true, false)) checkDelayedCommit(initial, timing, clear, burst = true)
        }
    }

    private fun checkDelayedCommit(initial: Int, timing: String, clear: Boolean, burst: Boolean = false) {
        val editor = editor("abc")
        editor.setSelection(3)
        var reads = 0
        lateinit var adapter: AndroidEditorConnection
        fun report(at: String) {
            if (at == timing) adapter.updateSelection(4, 4, previousStart = 3, previousEnd = 3)
        }
        val connection = object : InputConnectionWrapper(editor.onCreateInputConnection(EditorInfo()), false) {
            override fun finishComposingText(): Boolean { report("during"); return false }
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (!text.isNullOrEmpty()) return super.setComposingText(text, newCursorPosition)
                report("during")
                return false
            }
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
                reads++
                // A short reply can fit the stale cursor even while a newer span is active.
                return super.getTextBeforeCursor(minOf(n, 1), flags)
            }
            override fun sendKeyEvent(event: KeyEvent) = editor.dispatchKeyEvent(event)
        }
        adapter = AndroidEditorConnection(initial, initial) { connection }
        assertTrue(adapter.commitText("d"))
        if (burst) repeat(18) {
            adapter.setComposingText("n")
            adapter.setComposingText("ni")
        }
        adapter.setComposingText("n")
        report("before")
        if (clear) assertFalse(adapter.clearComposingText()) else adapter.finishComposingText()
        report("after")
        adapter.deleteBeforeCursor()
        assertTrue("Backspace changed the preceding word ($initial, $timing, $clear)", editor.text.toString() == "abcd")
        assertEquals(0, reads)
        adapter.updateSelection(editor.selectionStart, editor.selectionEnd)
        adapter.deleteBeforeCursor()
        assertTrue(editor.text.toString() == "abc")
        assertEquals(1, reads)
    }

    @Test fun backspaceAfterRefusedPreeditCleanupPreservesThePrecedingWordWithoutCursorReports() = onMain {
        for (finish in listOf(false, true)) {
            val editor = editor("abc")
            editor.setSelection(3)
            var reads = 0
            val connection = object : InputConnectionWrapper(editor.onCreateInputConnection(EditorInfo()), false) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
                    !text.isNullOrEmpty() && super.setComposingText(text, newCursorPosition)
                override fun finishComposingText() = false
                override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
                    reads++
                    return super.getTextBeforeCursor(n, flags)
                }
                override fun sendKeyEvent(event: KeyEvent) = editor.dispatchKeyEvent(event)
            }
            val adapter = AndroidEditorConnection(3, 3) { connection }
            adapter.setComposingText("n")
            if (finish) adapter.finishComposingText() else assertFalse(adapter.clearComposingText())
            assertTrue(editor.text.toString() == "abcn")
            adapter.deleteBeforeCursor()
            assertTrue("Backspace deleted text before the pending span", editor.text.toString() == "abc")
            assertEquals(0, reads)
            adapter.updateSelection(editor.selectionStart, editor.selectionEnd)
            adapter.deleteBeforeCursor()
            assertTrue(editor.text.toString() == "ab")
            assertEquals(1, reads)
        }
    }

    @Test fun backspaceTargetsTheSelectionInsteadOfADifferentComposingRegion() = onMain {
        for ((start, end) in listOf(4 to 6, 6 to 4, 2 to 4, 4 to 2, 1 to 3, 3 to 1)) {
            val expected = "aBCdefg".removeRange(minOf(start, end), maxOf(start, end))
            checkComposingBackspace(start, end, expected)
        }
    }

    @Test fun backspaceTargetsTheCursorInsteadOfTheStartOfAComposingRegion() = onMain {
        checkComposingBackspace(6, 6, "aBCdeg")
        checkComposingBackspace(2, 2, "aCdefg")
    }

    private fun checkComposingBackspace(start: Int, end: Int, expected: String) {
        val editor = editor("aBCdefg")
        editor.setSelection(start, end)
        val connection = object : InputConnectionWrapper(editor.onCreateInputConnection(EditorInfo()), false) {
            override fun sendKeyEvent(event: KeyEvent) = editor.dispatchKeyEvent(event)
        }
        assertTrue(connection.setComposingRegion(1, 3))
        val adapter = AndroidEditorConnection(start, end) { connection }
        adapter.updateSelection(start, end, 1, 3, start, end)
        adapter.deleteBeforeCursor()
        assertTrue("Backspace changed unrelated text", editor.text.toString() == expected)
        assertEquals(if (start == end) start - 1 else minOf(start, end), editor.selectionStart)
        assertEquals(editor.selectionStart, editor.selectionEnd)
    }

    @Test fun pairReplacesTheReportedComposingRegionAndKeepsTypingInside() = onMain {
        for (cursor in listOf(0, 3, 5, 7)) {
            val editor = editor("abXYZcd")
            editor.setSelection(cursor)
            val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
            val adapter = AndroidEditorConnection(cursor, cursor) { connection }
            assertTrue(connection.setComposingRegion(2, 5))
            adapter.updateSelection(editor.selectionStart, editor.selectionEnd, 2, 5, cursor, cursor)
            assertTrue(adapter.commitPairedText("()", 1))
            assertTrue(editor.text.toString() == "ab()cd")
            assertEquals(3, editor.selectionStart)
            assertEquals(3, editor.selectionEnd)
            assertTrue(adapter.commitText("x"))
            assertTrue(editor.text.toString() == "ab(x)cd")
        }
    }

    @Test fun movingFromASelectionAfterAnUnanchoredCommitInvalidatesEachOldTarget() = onMain {
        val editor = editor("abcdef")
        editor.setSelection(6)
        val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
        var invalidations = 0
        val adapter = AndroidEditorConnection(onContextInvalidated = { invalidations++ }) { connection }
        assertTrue(adapter.commitText("x"))
        editor.setSelection(5, 2)
        adapter.updateSelection(editor.selectionStart, editor.selectionEnd)
        assertEquals(3, adapter.selectedLength())
        editor.setSelection(1)
        adapter.updateSelection(editor.selectionStart, editor.selectionEnd, previousStart = 5, previousEnd = 2)
        assertEquals(2, invalidations)
        assertNull(adapter.selectedLength())
        adapter.deleteBeforeCursor()
        assertTrue(editor.text.toString() == "bcdefx")
    }

    @Test fun acceptedSelectionDeletionCannotForgetANewSelectionReportedDuringTheEdit() = onMain {
        val editor = editor("abcdef")
        editor.setSelection(1, 3)
        lateinit var adapter: AndroidEditorConnection
        val connection = object : InputConnectionWrapper(editor.onCreateInputConnection(EditorInfo()), false) {
            var commits = 0
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                val accepted = super.commitText(text, newCursorPosition)
                if (++commits == 1) {
                    editor.setSelection(4, 2)
                    adapter.updateSelection(4, 2, previousStart = 1, previousEnd = 3)
                }
                return accepted
            }
        }
        adapter = AndroidEditorConnection(1, 3) { connection }
        adapter.deleteBeforeCursor()
        assertEquals(2, adapter.selectedLength())
        adapter.deleteBeforeCursor()
        assertTrue(editor.text.toString() == "ad")
        assertEquals(2, connection.commits)
    }

    @Test fun secondBackspaceAfterExplicitRejectionCannotDeleteBeforeTheSelection() = onMain {
        for ((start, end) in listOf(1 to 5, 5 to 1)) {
            val original = "a选中🙂z"
            val editor = editor(original)
            editor.setSelection(start, end)
            lateinit var adapter: AndroidEditorConnection
            val connection = object : InputConnectionWrapper(editor.onCreateInputConnection(EditorInfo()), false) {
                var commits = 0
                var keys = 0
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    assertNull(adapter.selectedLength())
                    return ++commits > 1 && super.commitText(text, newCursorPosition)
                }

                override fun sendKeyEvent(event: KeyEvent): Boolean {
                    assertNull(adapter.selectedLength())
                    keys++
                    return false
                }
            }
            adapter = AndroidEditorConnection(start, end) { connection }
            adapter.deleteBeforeCursor()
            assertTrue(editor.text.toString() == original)
            assertEquals(1, connection.keys)
            assertEquals(4, adapter.selectedLength())
            adapter.deleteBeforeCursor()
            assertNull(adapter.selectedLength())
            assertTrue("Only the selection should be removed", editor.text.toString() == "az")
            assertEquals(2, connection.commits)
            assertEquals(1, connection.keys)
            assertEquals(1, editor.selectionStart)
            assertEquals(1, editor.selectionEnd)
        }
    }

    @Test fun unconfirmedSelectionReplacementLeavesTheNextBackspaceToTheHost() = onMain {
        for (throws in listOf(false, true)) {
            val original = "a选中🙂z"
            val editor = editor(original)
            editor.setSelection(1, 5)
            val connection = object : InputConnectionWrapper(editor.onCreateInputConnection(EditorInfo()), false) {
                var reads = 0
                val keys = mutableListOf<Int>()
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (throws) throw IllegalStateException()
                    return true // Dispatch succeeded, but the host hasn't replaced the selection.
                }

                override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
                    reads++
                    return super.getTextBeforeCursor(n, flags)
                }

                override fun sendKeyEvent(event: KeyEvent): Boolean {
                    assertEquals(KeyEvent.KEYCODE_DEL, event.keyCode)
                    keys += event.action
                    return editor.dispatchKeyEvent(event)
                }
            }
            val adapter = AndroidEditorConnection(1, 5) { connection }
            assertEquals(!throws, adapter.commitText("x"))
            assertTrue(connection.keys.isEmpty())
            adapter.deleteBeforeCursor()
            assertTrue("Backspace damaged adjacent text", editor.text.toString() == "az")
            assertEquals(0, connection.reads)
            assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), connection.keys)
            adapter.updateSelection(1, 1, previousStart = 1, previousEnd = 5)
            adapter.deleteBeforeCursor()
            assertTrue(editor.text.toString() == "z")
            assertEquals(1, connection.reads)
        }
    }

    @Test fun truncatedEmojiBeforeCursorIsDeletedByTheHostWithoutSplittingIt() = onMain {
        for ((sequence, visible) in listOf("🙂" to 1, "🙂" to 0, "👩‍🚀" to 3, "👩🏿‍🚀" to 5)) {
            val editor = editor("a${sequence}z")
            val cursor = 1 + sequence.length
            editor.setSelection(cursor)
            val connection = object : InputConnectionWrapper(editor.onCreateInputConnection(EditorInfo()), false) {
                var reads = 0
                val actions = mutableListOf<Int>()
                override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
                    reads++
                    return super.getTextBeforeCursor(n, flags)?.takeLast(visible)
                }
                override fun sendKeyEvent(event: KeyEvent): Boolean {
                    assertEquals(KeyEvent.KEYCODE_DEL, event.keyCode)
                    actions += event.action
                    return editor.dispatchKeyEvent(event)
                }
            }
            AndroidEditorConnection(cursor, cursor) { connection }.deleteBeforeCursor()
            assertEquals("az", editor.text.toString())
            assertEquals(1, editor.selectionStart)
            assertEquals(1, connection.reads)
            assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), connection.actions)
        }
    }

    @Test fun backspaceCannotApplyAnEmojiLengthAtANewCursorInTheSameEditor() = onMain {
        val original = "abc🙂def"
        val editor = editor(original)
        editor.setSelection(5)
        lateinit var adapter: AndroidEditorConnection
        val connection = object : InputConnectionWrapper(editor.onCreateInputConnection(EditorInfo()), false) {
            var moved = false
            override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? {
                val before = super.getTextBeforeCursor(n, flags)
                if (!moved) {
                    moved = true
                    editor.setSelection(2)
                    adapter.updateSelection(2, 2, previousStart = 5, previousEnd = 5)
                }
                return before
            }
        }
        adapter = AndroidEditorConnection(5, 5) { connection }
        adapter.deleteBeforeCursor()
        assertEquals(original, editor.text.toString())
        assertEquals(2, editor.selectionStart)
        adapter.deleteBeforeCursor()
        assertEquals("ac🙂def", editor.text.toString())
        assertEquals(1, editor.selectionStart)
    }

    @Test fun failedPairPlacementPreservesANewerSelectionForBackspace() = onMain {
        for (throws in listOf(false, true)) {
            for ((from, to) in listOf(3 to 5, 5 to 3)) {
                val editor = editor("abcde")
                editor.setSelection(1)
                lateinit var adapter: AndroidEditorConnection
                val connection = object : InputConnectionWrapper(editor.onCreateInputConnection(EditorInfo()), false) {
                    override fun setSelection(start: Int, end: Int): Boolean {
                        assertEquals(2, start)
                        assertEquals(start, end)
                        editor.setSelection(from, to)
                        adapter.updateSelection(from, to, previousStart = 3, previousEnd = 3)
                        if (throws) throw IllegalStateException("Caret request interrupted")
                        return false
                    }
                }
                adapter = AndroidEditorConnection(1, 1) { connection }
                org.junit.Assert.assertTrue(adapter.commitPairedText("()", 1))
                adapter.deleteBeforeCursor()
                org.junit.Assert.assertTrue(editor.text.toString() == "a()de")
                assertEquals(3, editor.selectionStart)
                assertEquals(3, editor.selectionEnd)
            }
        }
    }

    @Test fun privatePanelCommitTracksCursorWithoutNotifyingContextConsumers() = onMain {
        val editor = editor("before after")
        editor.setSelection(7)
        val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
        val adapter = AndroidEditorConnection(7, 7, onCommitted = { error("Panel text reached context consumers") }) { connection }
        org.junit.Assert.assertTrue(adapter.commitPanelText("fixture "))
        assertEquals("before fixture after", editor.text.toString())
        assertEquals(CursorUpdate.ACKNOWLEDGED, adapter.updateSelection(15, 15, previousStart = 7, previousEnd = 7))
        org.junit.Assert.assertFalse(adapter.reopenCommittedText("fixture "))
    }

    @Test fun trailingMarkOrOverlappingImageCannotLeaveAPartialIconAfterBackspace() = onMain {
        for ((value, overlap) in listOf("a[笑]\u0301z" to false, "a[笑]xz" to true)) {
            val editor = editor(value)
            editor.text.setSpan(ImageSpan(ColorDrawable()), 1, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (overlap) {
                editor.text.setSpan(ImageSpan(ColorDrawable()), 3, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (accept in listOf(true, false)) assertDelegatedBackspace(editor, value, accept)
        }
    }

    @Test fun partialImageSpanDelegatesOneGestureWithoutGuessingADeletionLength() = onMain {
        for ((left, right) in listOf("e" to "\u0301", "👩‍" to "🚀", "👍" to "🏽[笑]", "🇨" to "🇳")) {
            for (accept in listOf(true, false)) {
                val prefix = "前$left"
                val value = prefix + right + "后"
                val editor = editor(value)
                val cursor = value.length - 1
                val drawable = android.graphics.drawable.ColorDrawable(android.graphics.Color.BLUE)
                editor.text.setSpan(android.text.style.ImageSpan(drawable), prefix.length, cursor,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                assertDelegatedBackspace(editor, value, accept)
            }
        }
    }

    private fun assertDelegatedBackspace(editor: EditText, value: String, accept: Boolean) {
        val cursor = value.length - 1
        editor.setSelection(cursor)
        val keys = mutableListOf<Int>()
        val connection = object : InputConnectionWrapper(editor.onCreateInputConnection(EditorInfo()), false) {
            override fun sendKeyEvent(event: KeyEvent): Boolean {
                assertEquals(KeyEvent.KEYCODE_DEL, event.keyCode)
                keys += event.action
                return accept
            }
        }
        AndroidEditorConnection(cursor, cursor) { connection }.deleteBeforeCursor()
        assertTrue(editor.text.toString() == value)
        assertEquals(cursor, editor.selectionStart)
        val expected = if (accept) listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP) else listOf(KeyEvent.ACTION_DOWN)
        assertEquals(expected, keys)
    }

    @Test fun backspaceDeletesAnEditorProvidedImageSpanAsOneUnit() = onMain {
        val drawable = android.graphics.drawable.ColorDrawable(android.graphics.Color.BLUE).apply { setBounds(0, 0, 20, 20) }
        for (prefix in listOf("", "a")) {
            val editor = editor("${prefix}[微笑]z")
            val cursor = prefix.length + 4
            editor.text.setSpan(android.text.style.ImageSpan(drawable), prefix.length, cursor,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            editor.setSelection(cursor)
            val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
            AndroidEditorConnection(cursor, cursor) { connection }.deleteBeforeCursor()
            assertEquals(prefix + "z", editor.text.toString())
        }
    }

    @Test fun backspaceDeletesWholeEmojiSequencesAndCombiningCharacters() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ready = java.util.concurrent.CountDownLatch(1)
        val preparation = dev.zeroinput.ime.ui.EmojiCatalog.prepare(instrumentation.targetContext) { if (it) ready.countDown() }
        try {
            org.junit.Assert.assertTrue(ready.await(10, java.util.concurrent.TimeUnit.SECONDS))
            onMain {
                for (sequence in listOf("👨‍👩‍👧‍👦", "👩🏿‍🚀", "🇨🇳", "1️⃣", "❤️", "🫱🏻‍🫲🏿", "e\u0301")) {
                    val editor = editor("a${sequence}z")
                    val cursor = 1 + sequence.length
                    editor.setSelection(cursor)
                    val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
                    AndroidEditorConnection(cursor, cursor) { connection }.deleteBeforeCursor()
                    assertEquals("az", editor.text.toString())
                }
                val editor = editor("a🇨🇳🇨z")
                val cursor = "a🇨🇳🇨".length
                editor.setSelection(cursor)
                val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
                AndroidEditorConnection(cursor, cursor) { connection }.deleteBeforeCursor()
                assertEquals("a🇨🇳z", editor.text.toString())
                assertEquals("a🇨🇳".length, editor.selectionStart)
            }
        } finally { preparation.close() }
    }

    @Test fun backspaceKeepsPrependCharactersWithTheFollowingDigit() = onMain {
        val editor = editor("a\u06001z")
        editor.setSelection(3)
        val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
        AndroidEditorConnection(3, 3) { connection }.deleteBeforeCursor()
        assertEquals("az", editor.text.toString())
        assertEquals(1, editor.selectionStart)
    }

    @Test fun backspaceDeletesOnlySelectedTextInEitherSelectionDirection() = onMain {
        for ((selectionStart, selectionEnd) in listOf(1 to 5, 5 to 1)) {
            val editor = editor("a选中🙂z")
            editor.setSelection(selectionStart, selectionEnd)
            val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
            val adapter = AndroidEditorConnection(selectionStart, selectionEnd) { connection }

            adapter.deleteBeforeCursor()

            assertEquals("az", editor.text.toString())
            assertEquals(1, editor.selectionStart)
            assertEquals(1, editor.selectionEnd)
        }
    }

    @Test fun backspaceDeletesOneCodePointAtCollapsedCursor() = onMain {
        val editor = editor("a🙂z")
        editor.setSelection(3)
        val connection = checkNotNull(editor.onCreateInputConnection(EditorInfo()))
        val adapter = AndroidEditorConnection(3, 3) { connection }

        adapter.deleteBeforeCursor()

        assertEquals("az", editor.text.toString())
        assertEquals(1, editor.selectionStart)
    }

    private fun editor(text: String) = EditText(InstrumentationRegistry.getInstrumentation().targetContext).apply {
        inputType = InputType.TYPE_CLASS_TEXT
        setText(text)
    }

    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
