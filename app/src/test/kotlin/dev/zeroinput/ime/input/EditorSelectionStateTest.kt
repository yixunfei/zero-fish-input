package dev.zeroinput.ime.input

import android.view.inputmethod.InputConnection
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class EditorSelectionStateTest {
    @Test fun refusingAnEditKeepsOnlyTheEarlierPreeditAndItsPendingReports() {
        for (initial in listOf(-1, 3)) for (composing in listOf(false, true)) {
            val state = EditorSelectionState(initial, initial)
            state.replaced(1, composing = true)
            state.replaced(2, composing = true)
            repeat(2) {
                state.replaced(3, composing)
                assertTrue(state.restorePreeditAfterRejection())
                assertTrue(state.expectsPreedit())
                assertTrue(state.requiresHostBackspace())
                assertNull(state.expectedCommitRange(1))
                assertNull(state.verifiedRange(3))
                assertNull(state.selectedLength())
            }
            assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(4, 4, 3, 4, 3, 3))
            assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(5, 5, 3, 5, 4, 4))
            assertEquals(3, state.insertionStart())
            assertEquals(CursorUpdate.MOVED, state.updated(6, 6, previousStart = 5, previousEnd = 5))
            assertFalse(state.expectsPreedit())
            assertNull(state.verifiedRange(3))
        }
    }

    @Test fun aReportDuringDispatchCannotRestoreASupersededSpan() {
        for (initial in listOf(-1, 3)) {
            val state = EditorSelectionState(initial, initial)
            state.replaced(1, composing = true)
            state.replaced(2, composing = false)
            assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(5, 5, previousStart = 3, previousEnd = 3))
            assertFalse(state.restorePreeditAfterRejection())
            assertFalse(state.expectsPreedit())
        }
    }

    @Test fun refusingAnEditAfterTheEarlierSpanWasReportedDoesNotReuseTheLearningOrigin() {
        val state = EditorSelectionState(3, 3)
        state.replaced(2, composing = true)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(5, 5, 3, 5, 3, 3))
        state.replaced(1, composing = false)
        assertTrue(state.restorePreeditAfterRejection())
        assertNull(state.expectedCommitRange(1))
        assertEquals(CursorUpdate.MOVED, state.updated(6, 4, previousStart = 5, previousEnd = 5))
        assertFalse(state.expectsPreedit())
        assertEquals(2, state.selectedLength())
    }

    @Test fun losingLongPreeditHistoryKeepsEachEarlierCursorReportFromAuthorizingDeletion() {
        for (origin in listOf(-1, 3)) for (commits in listOf(1, 3, 35)) {
            val state = EditorSelectionState(origin, origin)
            repeat(commits) { state.replaced(1, composing = false) }
            repeat(40) { state.replaced(it + 1, composing = true) }
            state.replaced(0, composing = true)
            state.unknown()
            repeat(commits) {
                state.updated(4 + it, 4 + it, previousStart = 3 + it, previousEnd = 3 + it)
                assertTrue(state.requiresHostBackspace())
                assertNull(state.verifiedRange(1))
            }
            state.updated(3 + commits, 3 + commits)
            assertFalse(state.requiresHostBackspace())
        }
    }

    @Test fun confirmedBurstDoesNotCarryOldReportsIntoTheNextWord() {
        for (reportSpan in listOf(true, false)) {
            val state = EditorSelectionState(3, 3)
            state.replaced(1, composing = false)
            repeat(40) { state.replaced(it + 1, composing = true) }
            if (reportSpan) state.updated(44, 44, 4, 44)
            state.replaced(1, composing = false)
            assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(5, 5))
            assertFalse(state.requiresHostBackspace())
            assertEquals(EditorSelectionState.CommitRange(4, 5), state.verifiedRange(1))
            state.replaced(1, composing = true)
            state.unknown()
            state.updated(5, 5)
            assertFalse(state.requiresHostBackspace())
        }
    }

    @Test fun aDistinctFinalCursorCanStillAcknowledgeTheEntireBatch() {
        val state = EditorSelectionState(3, 3)
        state.replaced(1, composing = false)
        state.replaced(2, composing = true)
        state.replaced(1, composing = false)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(5, 5, previousStart = 3, previousEnd = 3))
        assertFalse(state.requiresHostBackspace())
        assertEquals(EditorSelectionState.CommitRange(4, 5), state.verifiedRange(1))
    }

    @Test fun anEarlierCommitAndAClearCanReportTheSameCursorDuringDispatch() {
        for (initial in listOf(-1, 3)) {
            val state = EditorSelectionState(initial, initial)
            state.replaced(1, composing = false)
            state.replaced(1, composing = true)
            state.replaced(0, composing = true)
            state.updated(4, 4, previousStart = 3, previousEnd = 3)
            state.unknown()
            assertTrue(state.requiresHostBackspace())
            state.updated(4, 4)
            assertFalse(state.requiresHostBackspace())
        }
    }

    @Test fun anOldCommitCannotReleaseBackspaceProtectionWhileTheFirstPreeditIsUnreported() {
        for (lostAnchor in listOf(false, true)) {
            val origin = if (lostAnchor) 3 else -1
            val state = EditorSelectionState(origin, origin)
            state.replaced(1, composing = false)
            state.replaced(1, composing = false)
            state.replaced(1, composing = true)
            if (lostAnchor) {
                state.replaced(0, composing = true)
                state.unknown()
            }
            for (end in 4..5) {
                state.updated(end, end, previousStart = end - 1, previousEnd = end - 1)
                assertTrue(state.requiresHostBackspace())
                assertNull(state.verifiedRange(1))
                assertNull(state.selectedLength())
                assertFalse(state.expectsPreedit())
            }
            state.updated(6, 6, previousStart = 5, previousEnd = 5)
            assertFalse(state.requiresHostBackspace())
        }
    }

    @Test fun aReportedSpanOrSelectionSupersedesTheOldUnconfirmedCommits() {
        for (selection in listOf(false, true)) {
            val state = EditorSelectionState(-1, -1)
            repeat(3) { state.replaced(1, composing = false) }
            state.replaced(1, composing = true)
            state.updated(4, 4)
            assertTrue(state.requiresHostBackspace())
            if (selection) {
                state.updated(5, 2)
                assertEquals(3, state.selectedLength())
                assertFalse(state.requiresHostBackspace())
            } else {
                state.updated(7, 7, 6, 7)
                assertTrue(state.requiresHostBackspace())
                state.updated(7, 7)
                assertFalse(state.requiresHostBackspace())
            }
        }
    }

    @Test fun `an unreported preedit protects adjacent text after a failed cleanup`() {
        for (start in listOf(-1, 3)) {
            val state = EditorSelectionState(start, start)
            state.replaced(1, composing = true)
            state.replaced(0, composing = true)
            state.unknown()
            assertTrue(state.requiresHostBackspace())
            state.updated(-1, -1)
            assertTrue(state.requiresHostBackspace())
            state.updated(3, 3)
            assertFalse(state.requiresHostBackspace())
        }
    }

    @Test fun `an earlier commit acknowledgement cannot retire a later composing guard`() {
        val state = EditorSelectionState(1, 1)
        state.replaced(2, composing = false)
        state.replaced(1, composing = true)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(3, 3, previousStart = 1, previousEnd = 1))
        state.finishComposition()
        assertTrue(state.requiresHostBackspace())
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(4, 4, previousStart = 3, previousEnd = 3))
        assertFalse(state.requiresHostBackspace())
    }

    @Test fun `reopening a word protects adjacent text before the first region callback`() {
        val state = EditorSelectionState(5, 5)
        state.reopened(EditorSelectionState.CommitRange(2, 5))
        state.unknown()
        assertTrue(state.requiresHostBackspace())
        state.updated(5, 5)
        assertFalse(state.requiresHostBackspace())
    }

    @Test fun `a coalesced final commit restores ordinary backspace without a separate preedit callback`() {
        for (start in listOf(-1, 3)) {
            val state = EditorSelectionState(start, start)
            state.replaced(2, composing = true)
            state.replaced(1, composing = false)
            assertTrue(state.requiresHostBackspace())
            assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(4, 4, previousStart = start, previousEnd = start))
            assertFalse(state.requiresHostBackspace())
            assertEquals(4, state.acknowledgedCursor())
        }
    }

    @Test fun `only a current cursor report can retire the composing deletion guard`() {
        val state = EditorSelectionState(5, 5)
        state.updated(5, 5, 1, 3, 5, 5)
        assertTrue(state.requiresHostBackspace())
        assertEquals(CursorUpdate.IGNORED, state.updated(5, 5, previousStart = 9, previousEnd = 9))
        assertTrue(state.requiresHostBackspace())
        state.unknown()
        state.updated(-1, -1)
        assertTrue(state.requiresHostBackspace())
        state.updated(4, 4)
        assertFalse(state.requiresHostBackspace())
        assertEquals(CursorUpdate.IGNORED, state.updated(4, 4, 1, 3, 9, 9))
        assertFalse(state.requiresHostBackspace())
    }

    @Test fun `a delayed composition near the offset limit cannot authorize a wrapped replacement`() {
        val state = EditorSelectionState(-1, -1)
        state.replaced(1, composing = true)
        state.replaced(2, composing = false)
        val end = Int.MAX_VALUE
        state.updated(end, end, end - 1, end)
        assertFalse(state.hasCommitAt(end - 1, 2))
        assertNull(state.insertionStart())
        state.updated(4, 4)
        assertEquals(4, state.insertionStart())
    }

    @Test fun `a replacement ending exactly at the offset limit remains valid`() {
        val end = Int.MAX_VALUE
        val state = EditorSelectionState(end - 2, end - 2)
        state.replaced(2, composing = false)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(end, end))
        assertEquals(EditorSelectionState.CommitRange(end - 2, end), state.verifiedRange(2))
    }

    @Test fun `a host span locates replacements without granting preedit cleanup`() {
        val state = EditorSelectionState(7, 7)
        assertEquals(CursorUpdate.MOVED, state.updated(7, 7, 2, 5, 7, 7))
        assertFalse(state.expectsPreedit())
        assertEquals(2, state.insertionStart())
        state.replaced(4, composing = true)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(6, 6, 2, 6, 7, 7))
        assertTrue(state.expectsPreedit())
        state.replaced(1, composing = false)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(3, 3, previousStart = 6, previousEnd = 6))
        assertEquals(EditorSelectionState.CommitRange(2, 3), state.verifiedRange(1))
    }

    @Test fun `an invalid span cannot authorize a caret move or a guessed commit range`() {
        for (span in listOf(-1 to 2, 0 to -1, 1 to 1, 3 to 2, -2 to -2)) {
            val state = EditorSelectionState(7, 7)
            state.updated(7, 7, span.first, span.second, 7, 7)
            assertNull(state.insertionStart())
            state.replaced(2, composing = false)
            assertFalse(state.hasCommitAt(7, 2))
            state.updated(9, 9, previousStart = 7, previousEnd = 7)
            assertNull(state.verifiedRange(2))
            assertEquals(9, state.insertionStart())
        }
    }

    @Test fun `selection after an unanchored commit retires the old cursor expectation`() {
        for ((start, end) in listOf(2 to 5, 5 to 2)) {
            val state = EditorSelectionState(-1, -1)
            state.replaced(1, composing = false)
            assertEquals(CursorUpdate.MOVED, state.updated(start, end))
            assertEquals(CursorUpdate.MOVED, state.updated(6, 6, previousStart = start, previousEnd = end))
            assertEquals(6, state.acknowledgedCursor())
        }
    }

    @Test fun `an old unanchored preedit cannot replace the next confirmed range`() {
        val state = EditorSelectionState(-1, -1)
        state.replaced(1, composing = true)
        state.replaced(2, composing = false)
        assertEquals(CursorUpdate.MOVED, state.updated(5, 2))
        state.replaced(1, composing = false)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(3, 3, previousStart = 5, previousEnd = 2))
        assertEquals(EditorSelectionState.CommitRange(2, 3), state.verifiedRange(1))
    }

    @Test fun `moving away from an unknown preedit revokes its replacement origin`() {
        val state = EditorSelectionState(-1, -1)
        state.replaced(2, composing = true)
        assertEquals(CursorUpdate.MOVED, state.updated(8, 8))
        assertFalse(state.expectsPreedit())
        assertEquals(CursorUpdate.MOVED, state.updated(6, 6, 4, 6, previousStart = 8, previousEnd = 8))
    }

    @Test fun `a pending replacement protects adjacent text without authorizing selection reads`() {
        val state = EditorSelectionState(5, 1)
        state.replaced(1, composing = false)
        assertNull(state.selectedLength())
        assertTrue(state.mayHaveSelection)
        state.updated(2, 2, previousStart = 9, previousEnd = 9)
        assertTrue(state.mayHaveSelection)
        state.updated(2, 2, previousStart = 5, previousEnd = 1)
        assertFalse(state.mayHaveSelection)
        assertEquals(2, state.acknowledgedCursor())
    }

    @Test fun `losing the anchor does not establish a collapsed cursor`() {
        val state = EditorSelectionState(0, 0)
        state.updated(1, 3, previousStart = 0, previousEnd = 0)
        state.unknown()
        assertNull(state.selectedLength())
        assertNull(state.insertionStart())
        assertTrue(state.mayHaveSelection)
        state.updated(-1, -1)
        assertTrue(state.mayHaveSelection)
        state.updated(1, 1)
        assertFalse(state.mayHaveSelection)
    }

    @Test fun `accepted cursor with missing previous offsets starts a new receipt chain`() {
        for ((oldStart, oldEnd) in listOf(-1 to -1, 0 to -1, -1 to 0)) {
            val state = EditorSelectionState(0, 0)
            val before = state.reportedSelection()
            val oldRange = checkNotNull(state.expectedCommitRange(2))
            state.replaced(2, composing = false)
            assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(2, 2, previousStart = oldStart, previousEnd = oldEnd))
            assertFalse(state.confirmsCommit(oldRange, before, oldStart, oldEnd))
            assertEquals(EditorSelectionState.CommitRange(2, 4), state.expectedCommitRange(2))
        }
    }

    @Test fun `an ignored late preedit without previous offsets cannot move the learning origin`() {
        val state = EditorSelectionState(0, 0)
        state.replaced(4, composing = true)
        state.replaced(2, composing = false)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(2, 2, previousStart = 0, previousEnd = 0))
        assertEquals(CursorUpdate.IGNORED, state.updated(4, 4, 0, 4))
        assertEquals(EditorSelectionState.Selection(2, 2), state.reportedSelection())
        assertEquals(EditorSelectionState.CommitRange(2, 3), state.expectedCommitRange(1))
        assertEquals(2, state.acknowledgedCursor())
    }

    @Test fun `a host reset after a rejected edit preserves the independent report chain`() {
        val state = EditorSelectionState(3, 3)
        state.replaced(1, composing = true)
        // The typing cursor ignores this reset to keep the current preedit responsive.
        assertEquals(CursorUpdate.IGNORED, state.updated(0, 0, previousStart = 3, previousEnd = 3))
        assertEquals(3, state.insertionStart())
        assertEquals(CursorUpdate.IGNORED, state.updated(2, 2, 0, 2, previousStart = 0, previousEnd = 0))
        val before = state.reportedSelection()
        val range = checkNotNull(state.expectedCommitRange(1))
        assertEquals(EditorSelectionState.CommitRange(0, 1), range)
        state.updated(1, 1, previousStart = 2, previousEnd = 2)
        assertTrue(state.confirmsCommit(range, before, 2, 2))
    }

    @Test fun `malformed replacement metadata has no learning origin`() {
        for (span in listOf(-1 to 2, 0 to -1, 1 to 1, 3 to 2, -2 to -2)) {
            val state = EditorSelectionState(0, 0)
            state.updated(2, 2, span.first, span.second, 0, 0)
            assertNull(state.expectedCommitRange(1))
        }
        val state = EditorSelectionState(3, 1)
        assertEquals(EditorSelectionState.CommitRange(1, 2), state.expectedCommitRange(1))
        state.updated(-1, -1, 0, 1, 3, 1)
        assertNull(state.expectedCommitRange(1))
        state.updated(Int.MAX_VALUE, Int.MAX_VALUE)
        assertNull(state.expectedCommitRange(1))
    }

    @Test fun `revoked connection ignores late selection without mutating its anchor`() {
        val adapter = AndroidEditorConnection(4, 4, current = { null })
        assertEquals(CursorUpdate.IGNORED, adapter.updateSelection(1, 3, previousStart = 0, previousEnd = 0))
        assertNull(adapter.selectedLength())
    }

    @Test fun `selection from an unrelated previous anchor cannot corrupt a new session`() {
        val state = EditorSelectionState(10, 10)
        state.replaced(2, composing = true)
        assertEquals(CursorUpdate.IGNORED, state.updated(2, 2, 0, 2, previousStart = 1, previousEnd = 1))
        assertEquals(10, state.insertionStart())
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(12, 12, 10, 12, previousStart = 10, previousEnd = 10))
        assertEquals(CursorUpdate.MOVED, state.updated(8, 8, previousStart = 12, previousEnd = 12))
    }

    @Test fun `synchronous editor acknowledgements do not invalidate successive preedits or commit`() {
        var invalidations = 0
        lateinit var adapter: AndroidEditorConnection
        var cursor = 0
        val input = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java),
        ) { _, method, args ->
            when (method.name) {
                "setComposingText" -> {
                    val text = args!![0].toString()
                    cursor = text.length
                    adapter.updateSelection(cursor, cursor, if (text.isEmpty()) -1 else 0,
                        if (text.isEmpty()) -1 else cursor)
                    true
                }
                "finishComposingText" -> {
                    adapter.updateSelection(cursor, cursor)
                    true
                }
                "commitText" -> {
                    cursor = args!![0].toString().length
                    adapter.updateSelection(cursor, cursor)
                    true
                }
                else -> false
            }
        } as InputConnection
        adapter = AndroidEditorConnection(0, 0, onContextInvalidated = { invalidations++ }, current = { input })

        adapter.setComposingText("d")
        adapter.setComposingText("da")
        adapter.commitText("da")

        assertEquals(0, invalidations)
    }

    @Test fun `finishing and reopening composition acknowledge span changes at the same cursor`() {
        val state = EditorSelectionState(0, 0)
        state.replaced(2, composing = true)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(2, 2, 0, 2))
        state.finishComposition()
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(2, 2))
        state.reopened(EditorSelectionState.CommitRange(0, 2))
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(2, 2, 0, 2))
    }

    @Test fun `long burst with coalesced callbacks preserves the composing origin`() {
        val state = EditorSelectionState(4, 4)
        repeat(64) { state.replaced(it + 1, composing = true) }
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(68, 68, 4, 68))
        state.replaced(2, composing = false)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(6, 6))
        assertEquals(EditorSelectionState.CommitRange(4, 6), state.verifiedRange(2))
    }

    @Test fun `old acknowledgement after more than thirty two edits does not end composition`() {
        val state = EditorSelectionState(0, 0)
        repeat(40) { state.replaced(it + 1, composing = true) }
        state.replaced(40, composing = false)

        assertEquals(CursorUpdate.IGNORED, state.updated(1, 1, 0, 1, previousStart = 0, previousEnd = 0))
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(40, 40, previousStart = 40, previousEnd = 40))
        assertEquals(EditorSelectionState.CommitRange(0, 40), state.verifiedRange(40))
        assertEquals(CursorUpdate.MOVED, state.updated(10, 10, previousStart = 40, previousEnd = 40))
    }

    @Test fun `delayed acknowledgement from an earlier word does not end the next composition`() {
        val state = EditorSelectionState(0, 0)
        repeat(40) { state.replaced(it + 1, composing = true) }
        state.replaced(40, composing = false)
        state.replaced(1, composing = true)

        assertEquals(CursorUpdate.IGNORED, state.updated(1, 1, 0, 1, previousStart = 0, previousEnd = 0))
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(41, 41, 40, 41, previousStart = 40, previousEnd = 40))
    }

    @Test fun `delayed cursor move from before a new composition does not cancel it`() {
        val state = EditorSelectionState(2, 2)
        state.replaced(1, composing = true)

        assertEquals(CursorUpdate.IGNORED, state.updated(0, 0, previousStart = 2, previousEnd = 2))
        assertEquals(CursorUpdate.MOVED, state.updated(0, 0, previousStart = 3, previousEnd = 3))
    }

    @Test fun `unknown initial cursor anchors on the first composing span without dropping rapid input`() {
        val state = EditorSelectionState(-1, -1)
        state.replaced(1, composing = true)
        state.replaced(2, composing = true)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(7, 7, 5, 7))
        state.replaced(2, composing = false)
        assertEquals(CursorUpdate.IGNORED, state.updated(6, 6, 5, 6))
        assertEquals(CursorUpdate.IGNORED, state.updated(7, 7, 5, 7))
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(7, 7))
        assertEquals(EditorSelectionState.CommitRange(5, 7), state.verifiedRange(2))
    }

    @Test fun `unknown final cursor never invents a verified commit range`() {
        val state = EditorSelectionState(-1, -1)
        state.replaced(2, composing = true)
        state.replaced(2, composing = false)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(7, 7))
        assertNull(state.verifiedRange(2))
        assertEquals(CursorUpdate.MOVED, state.updated(3, 3))
    }

    @Test fun `unknown composing state still rejects an external cursor move`() {
        val state = EditorSelectionState(-1, -1)
        state.replaced(2, composing = true)
        assertEquals(CursorUpdate.MOVED, state.updated(8, 8))
    }
    @Test fun `commit replaces the complete composition and waits for cursor acknowledgement`() {
        val state = EditorSelectionState(4, 4)
        state.replaced(2, composing = true)
        state.replaced(6, composing = true)
        state.replaced(2, composing = false)
        assertNull(state.verifiedRange(2))
        state.updated(6, 6, 4, 6)
        state.updated(10, 10, 4, 10)
        state.updated(6, 6)
        assertEquals(EditorSelectionState.CommitRange(4, 6), state.verifiedRange(2))
    }

    @Test fun `coalesced final callback acknowledges earlier preedit at the same position`() {
        val state = EditorSelectionState(0, 0)
        state.replaced(2, composing = true)
        state.replaced(5, composing = true)
        state.replaced(2, composing = false)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(2, 2))
        assertEquals(EditorSelectionState.CommitRange(0, 2), state.verifiedRange(2))
    }

    @Test fun `cursor move selection invalidation and unknown initial location reject reopening`() {
        val state = EditorSelectionState(0, 0)
        state.replaced(2, composing = false)
        state.updated(2, 2)
        assertNotNull(state.verifiedRange(2))
        assertEquals(CursorUpdate.MOVED, state.updated(0, 0))
        state.updated(2, 2)
        assertNull(state.verifiedRange(2))
        val unknown = EditorSelectionState(-1, -1)
        unknown.replaced(2, composing = false)
        assertNull(unknown.verifiedRange(2))
    }

    @Test fun `moving cursor to an acknowledged position invalidates the active composition`() {
        val state = EditorSelectionState(0, 0)
        state.replaced(1, composing = false)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(1, 1, previousStart = 0, previousEnd = 0))
        state.replaced(1, composing = true)
        assertEquals(CursorUpdate.ACKNOWLEDGED, state.updated(2, 2, 1, 2, previousStart = 1, previousEnd = 1))

        assertEquals(CursorUpdate.IGNORED, state.updated(1, 1, previousStart = 0, previousEnd = 0))
        assertEquals(CursorUpdate.MOVED, state.updated(1, 1, previousStart = 2, previousEnd = 2))
        assertNull(state.verifiedRange(2))
    }

    @Test fun `acknowledged batched edits can reopen but another edit revokes the old range`() {
        val state = EditorSelectionState(1, 4)
        state.replaced(3, composing = true)
        state.replaced(2, composing = false)
        state.updated(3, 3)
        val range = checkNotNull(state.verifiedRange(2))
        state.reopened(range)
        state.replaced(7, composing = true)
        state.updated(8, 8, 1, 8)
        assertNull(state.verifiedRange(2))
        state.replaced(2, composing = false)
        state.updated(3, 3)
        assertEquals(EditorSelectionState.CommitRange(1, 3), state.verifiedRange(2))
        state.invalidate()
        assertNull(state.verifiedRange(2))
    }
}
