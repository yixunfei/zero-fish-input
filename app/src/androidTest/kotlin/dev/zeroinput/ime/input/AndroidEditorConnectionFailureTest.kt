package dev.zeroinput.ime.input

import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.zeroinput.ime.core.CommitTextResult
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidEditorConnectionFailureTest {
    @Test fun preeditClearCannotFollowTheCursorToAnotherConnectionBeforeDispatchOrRetry() {
        for (retry in listOf(false, true)) {
            var extraClears = 0
            val original = object : Fixture("") {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int) = !text.isNullOrEmpty()
            }
            val replacement = object : Fixture("") {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    extraClears++
                    return true
                }
            }
            var current: InputConnection = original
            val adapter = AndroidEditorConnection(0, 0) { current }
            adapter.setComposingText("n")
            if (retry) assertEquals(CommitTextResult.REJECTED, adapter.clearComposingTextResult())
            current = replacement
            assertEquals(CommitTextResult.UNKNOWN, adapter.clearComposingTextResult())
            assertEquals(0, extraClears)
        }
    }

    @Test fun onlyAnUnacknowledgedRefusalOnTheSameConnectionAllowsAnotherClear() {
        for (initial in listOf(-1, 3)) {
            for (failure in listOf("refused", "reported", "rebound", "threw", "finish")) {
                lateinit var adapter: AndroidEditorConnection
                var current: InputConnection? = null
                var clears = 0
                val host = object : Fixture("") {
                    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        if (!text.isNullOrEmpty() || ++clears > 1) return true
                        when (failure) {
                            "reported" -> adapter.updateSelection(3, 3, previousStart = 3, previousEnd = 3)
                            "rebound" -> current = null
                            "threw" -> throw IllegalStateException()
                            "finish" -> return true
                        }
                        return false
                    }
                    override fun finishComposingText() = failure != "finish"
                }
                current = host
                adapter = AndroidEditorConnection(initial, initial) { current }
                adapter.setComposingText("n")
                val refused = failure == "refused"
                assertEquals(failure, if (refused) CommitTextResult.REJECTED else CommitTextResult.UNKNOWN,
                    adapter.clearComposingTextResult())
                current = host
                assertEquals(failure, refused, adapter.clearComposingText())
                assertEquals(if (refused) 2 else 1, clears)
                assertEquals(0, host.deletes + host.keys)
            }
        }
    }

    @Test fun panelEditsReportTheOriginalOutcomeWithoutPublishingPrivateText() {
        for (result in CommitTextResult.entries) {
            var writes = 0
            val host = object : Fixture("") {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (result == CommitTextResult.REJECTED) return false
                    writes++
                    if (result == CommitTextResult.UNKNOWN) throw IllegalStateException()
                    return true
                }
            }
            val adapter = AndroidEditorConnection(0, 0, onCommitted = { fail("Panel contents reached ranking") }) { host }
            assertEquals(result, adapter.commitPanelTextResult("fixture"))
            assertEquals(if (result == CommitTextResult.REJECTED) 0 else 1, writes)
        }
    }

    @Test fun rejectedFallbackCannotRestoreASelectionAfterTheEditorChangesIt() {
        lateinit var adapter: AndroidEditorConnection
        val input = object : Fixture("") {
            override fun commitText(text: CharSequence?, newCursorPosition: Int) = false
            override fun sendKeyEvent(event: KeyEvent?): Boolean {
                adapter.updateSelection(6, 7, previousStart = 1, previousEnd = 4)
                return false
            }
        }
        adapter = AndroidEditorConnection(1, 4) { input }
        adapter.deleteBeforeCursor()
        assertEquals(1, adapter.selectedLength())
    }

    @Test fun unchangedCursorDuringReadStillAllowsOneBackspace() {
        lateinit var editor: AndroidEditorConnection
        val connection = object : Fixture("") {
            override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? {
                editor.updateSelection(1, 1, previousStart = 1, previousEnd = 1)
                return super.getTextBeforeCursor(length, flags)
            }
        }
        editor = AndroidEditorConnection(1, 1) { connection }
        editor.deleteBeforeCursor()
        assertEquals(1, connection.deletes)
        assertEquals(0, connection.keys)
    }

    @Test fun nestedCommitKeepsItsReceiptEvenIfTheOuterBackspaceFails() {
        for (stage in listOf("read", "boundary", "delete")) {
            lateinit var editor: AndroidEditorConnection
            var confirmed = 0
            val connection = object : Fixture("") {
                fun interrupt(): Nothing {
                    assertEquals(CommitTextResult.ACCEPTED, editor.commitTextWithConfirmation("y") { confirmed++ })
                    throw IllegalStateException("Outer operation stopped")
                }
                override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence = when (stage) {
                    "read" -> interrupt()
                    "boundary" -> object : CharSequence by "x" {
                        override fun toString(): String = interrupt()
                    }
                    else -> "x"
                }
                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    editor.updateSelection(1, 1)
                    interrupt()
                }
            }
            editor = AndroidEditorConnection(1, 1) { connection }
            editor.deleteBeforeCursor()
            assertEquals(1, connection.commits)
            assertEquals(0, connection.keys)
            assertEquals(0, confirmed)
            editor.updateSelection(2, 2, previousStart = 1, previousEnd = 1)
            assertEquals(1, confirmed)
        }
    }

    @Test fun sameEditorMoveDuringInvalidationStopsSelectionDeletionAndSensitiveKeys() {
        for (operation in listOf("selected", "sensitive", "enter", "action")) {
            val connection = Fixture("")
            lateinit var editor: AndroidEditorConnection
            var moved = false
            editor = AndroidEditorConnection(1, 3, onContextInvalidated = {
                if (!moved) {
                    moved = true
                    editor.updateSelection(4, 5, previousStart = 1, previousEnd = 3)
                }
            }) { connection }
            when (operation) {
                "selected" -> editor.deleteBeforeCursor()
                "sensitive" -> editor.deleteWithoutReading()
                "enter" -> editor.sendEnterKey()
                "action" -> assertEquals(CommitTextResult.UNKNOWN, editor.performEditorActionResult(1))
            }
            assertTrue(moved)
            assertEquals(0, connection.reads + connection.commits + connection.deletes + connection.keys)
            assertEquals(1, editor.selectedLength())
        }
    }

    @Test fun rejectedDeleteCannotFallBackAfterTheCursorMovesAwayAndReturns() {
        for (selected in listOf(false, true)) {
            val start = if (selected) 0 else 1
            lateinit var editor: AndroidEditorConnection
            val connection = object : Fixture("") {
                fun reject(): Boolean {
                    editor.updateSelection(3, 3, previousStart = start, previousEnd = 1)
                    editor.updateSelection(start, 1, previousStart = 3, previousEnd = 3)
                    return false
                }
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    commits++
                    return reject()
                }
                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    deletes++
                    return reject()
                }
            }
            editor = AndroidEditorConnection(start, 1) { connection }
            editor.deleteBeforeCursor()
            assertEquals(1, connection.commits + connection.deletes)
            assertEquals(0, connection.keys)
        }
    }

    @Test fun labelDeleteRejectionAfterCursorMoveDoesNotDeleteAnotherCharacter() {
        lateinit var editor: AndroidEditorConnection
        val connection = object : Fixture("") {
            override fun getTextBeforeCursor(length: Int, flags: Int) = "a[微笑]"
            override fun sendKeyEvent(event: KeyEvent?): Boolean {
                super.sendKeyEvent(event)
                editor.updateSelection(1, 1, previousStart = 5, previousEnd = 5)
                return false
            }
        }
        editor = AndroidEditorConnection(5, 5) { connection }
        editor.deleteBeforeCursor()
        assertEquals(1, connection.keys)
        assertEquals(0, connection.deletes)
    }

    @Test fun rejectedActionCannotAuthorizeEnterAfterTheSameEditorChangesSelection() {
        lateinit var editor: AndroidEditorConnection
        val connection = object : Fixture("") {
            override fun performEditorAction(editorAction: Int): Boolean {
                editor.updateSelection(4, 6, previousStart = 0, previousEnd = 0)
                return false
            }
        }
        editor = AndroidEditorConnection(0, 0) { connection }
        assertEquals(CommitTextResult.UNKNOWN, editor.performEditorActionResult(1))
        assertEquals(2, editor.selectedLength())
    }

    @Test fun keyUpFailureCannotDiscardASelectionReportedDuringKeyDown() {
        for (operation in listOf("enter", "sensitive", "backspace")) {
            lateinit var editor: AndroidEditorConnection
            val connection = object : Fixture("") {
                override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? = null
                override fun sendKeyEvent(event: KeyEvent?): Boolean {
                    super.sendKeyEvent(event)
                    if (event?.action == KeyEvent.ACTION_UP) throw IllegalStateException()
                    editor.updateSelection(2, 4, previousStart = 1, previousEnd = 1)
                    return true
                }
            }
            editor = AndroidEditorConnection(1, 1) { connection }
            when (operation) {
                "enter" -> editor.sendEnterKey()
                "sensitive" -> editor.deleteWithoutReading()
                else -> editor.deleteBeforeCursor()
            }
            assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP), connection.keyEvents.map { it.first })
            assertEquals(2, editor.selectedLength())
            editor.deleteBeforeCursor()
            assertEquals(1, connection.commits)
            assertEquals(0, connection.deletes)
            assertEquals(2, connection.keys)
        }
    }

    @Test fun keyUpFailureCannotCancelANewerCommitReceipt() {
        lateinit var editor: AndroidEditorConnection
        var confirmed = 0
        val connection = object : Fixture("") {
            override fun sendKeyEvent(event: KeyEvent?): Boolean {
                super.sendKeyEvent(event)
                if (event?.action == KeyEvent.ACTION_UP) throw IllegalStateException()
                editor.updateSelection(1, 1)
                assertEquals(CommitTextResult.ACCEPTED, editor.commitTextWithConfirmation("y") { confirmed++ })
                return true
            }
        }
        editor = AndroidEditorConnection(0, 0) { connection }
        editor.sendEnterKey()
        assertEquals(2, connection.keys)
        assertEquals(1, connection.commits)
        assertEquals(0, confirmed)
        repeat(2) { editor.updateSelection(2, 2, previousStart = 1, previousEnd = 1) }
        assertEquals(1, confirmed)
    }

    @Test fun failedKeyUpStillInvalidatesTheOriginalGestureWithoutRetry() {
        var invalidated = 0
        val connection = object : Fixture("") {
            override fun sendKeyEvent(event: KeyEvent?): Boolean {
                super.sendKeyEvent(event)
                if (event?.action == KeyEvent.ACTION_UP) throw IllegalStateException()
                return true
            }
        }
        val editor = AndroidEditorConnection(1, 1, onContextInvalidated = { invalidated++ }) { connection }
        editor.deleteWithoutReading()
        assertEquals(2, invalidated)
        assertEquals(2, connection.keys)
        assertEquals(0, connection.reads + connection.deletes + connection.commits)
    }

    @Test fun editorChangeDuringKeyDownStopsTheGestureWithoutRetryingInEitherEditor() {
        for (operation in listOf("enter", "sensitive", "label", "unavailable")) {
            val replacement = Fixture("")
            var current: InputConnection? = null
            val old = object : Fixture("") {
                override fun getTextBeforeCursor(length: Int, flags: Int) =
                    if (operation == "unavailable") null else "a[微笑]"
                override fun sendKeyEvent(event: KeyEvent?): Boolean {
                    current = replacement
                    return super.sendKeyEvent(event)
                }
            }
            current = old
            val editor = AndroidEditorConnection { current }
            when (operation) {
                "enter" -> editor.sendEnterKey()
                "sensitive" -> editor.deleteWithoutReading()
                else -> editor.deleteBeforeCursor()
            }
            assertEquals(listOf(KeyEvent.ACTION_DOWN), old.keyEvents.map { it.first })
            assertEquals(0, old.deletes + replacement.deletes + replacement.keys)
        }
    }

    @Test fun cursorMoveDuringReconversionCannotAuthorizeTheOriginalRangeEvenAfterMovingBack() {
        for (stage in listOf("begin", "read", "region", "end")) {
            lateinit var editor: AndroidEditorConnection
            var regions = 0
            val input = object : Fixture("") {
                private fun move(at: String) {
                    if (at != stage) return
                    editor.updateSelection(3, 3, previousStart = 1, previousEnd = 1)
                    editor.updateSelection(1, 1, previousStart = 3, previousEnd = 3)
                }
                override fun beginBatchEdit(): Boolean { move("begin"); return true }
                override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? {
                    move("read")
                    return super.getTextBeforeCursor(length, flags)
                }
                override fun setComposingRegion(start: Int, end: Int): Boolean {
                    regions++
                    move("region")
                    return true
                }
                override fun endBatchEdit(): Boolean { move("end"); return super.endBatchEdit() }
            }
            editor = committedEditor(input)
            assertFalse(stage, editor.reopenCommittedText("x"))
            assertEquals(if (stage == "begin") 0 else 1, input.reads)
            assertEquals(if (stage == "begin" || stage == "read") 0 else 1, regions)
            assertEquals(1, input.batchEnds)
            assertFalse(editor.reopenCommittedText("x"))
        }
    }

    @Test fun explicitRevocationDuringReadPreventsRegionPlacement() {
        lateinit var editor: AndroidEditorConnection
        val input = object : Fixture("") {
            override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence {
                editor.invalidateReconversion()
                return "x"
            }
            override fun setComposingRegion(start: Int, end: Int): Boolean =
                throw AssertionError("Revoked range must not be reopened")
        }
        editor = committedEditor(input)
        assertFalse(editor.reopenCommittedText("x"))
        assertEquals(1, input.batchEnds)
    }

    @Test fun reconversionRejectsBrokenOrOversizedCursorTextWithoutCopyingIt() {
        for (reply in listOf(
            object : CharSequence by "xy" {
                override fun get(index: Int): Char = throw AssertionError("Oversized result inspected")
                override fun toString(): String = throw AssertionError("Oversized result copied")
            },
            object : CharSequence by "x" {
                override val length: Int get() = throw IllegalStateException()
            },
            object : CharSequence by "x" {
                override fun get(index: Int): Char = throw IllegalStateException()
                override fun toString(): String = throw IllegalStateException()
            },
        )) {
            val input = object : Fixture("") {
                override fun getTextBeforeCursor(length: Int, flags: Int) = reply
                override fun setComposingRegion(start: Int, end: Int): Boolean =
                    throw AssertionError("Invalid reply must not be reopened")
            }
            val editor = committedEditor(input)
            assertFalse(editor.reopenCommittedText("x"))
            assertEquals(1, input.batchEnds)
            assertFalse(editor.reopenCommittedText("x"))
        }
    }

    private fun committedEditor(input: InputConnection) = AndroidEditorConnection(0, 0) { input }.also {
        assertTrue(it.commitText("x"))
        it.updateSelection(1, 1, previousStart = 0, previousEnd = 0)
    }

    @Test fun acceptedCommitAfterUnbindingCannotFeedRankingOrAnnouncements() {
        for (paired in listOf(false, true)) {
            var bound = true
            val input = object : Fixture("") {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    bound = false
                    return super.commitText(text, newCursorPosition)
                }
            }
            var published = 0
            val adapter = AndroidEditorConnection(0, 0, onCommitted = { if (it != null) published++ }) {
                input.takeIf { bound }
            }
            val result = if (paired) adapter.commitPairedTextResult("()", 1) else adapter.commitTextResult("x")
            assertEquals(CommitTextResult.ACCEPTED, result)
            assertEquals(1, input.commits)
            assertEquals(0, input.selections)
            assertEquals(0, published)
        }
    }

    @Test fun pairRejectionIsDefinitiveOnlyWhileTheSameEditorRemainsBound() {
        for (detach in listOf(false, true)) {
            var bound = true
            val input = object : Fixture("") {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    bound = !detach
                    return false
                }
            }
            val adapter = AndroidEditorConnection(0, 0) { input.takeIf { bound } }
            val expected = if (detach) CommitTextResult.UNKNOWN else CommitTextResult.REJECTED
            assertEquals(expected, adapter.commitPairedTextResult("()", 1))
            assertEquals(0, input.selections)
        }
    }

    @Test fun clearingPreeditStopsBeforeFinishIfTheEditorUnbinds() {
        var bound = true
        var finishes = 0
        val input = object : Fixture("") {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (text.isNullOrEmpty()) bound = false
                return true
            }
            override fun finishComposingText(): Boolean { finishes++; return true }
        }
        val adapter = AndroidEditorConnection { input.takeIf { bound } }
        adapter.setComposingText("n")
        assertFalse(adapter.clearComposingText())
        assertFalse(bound)
        assertEquals(0, finishes)
    }

    @Test fun refusalCannotRestoreAnOldSpanWhenTheEditorAlreadyReportedItsReplacement() {
        for (initial in listOf(-1, 3)) {
            lateinit var adapter: AndroidEditorConnection
            var clears = 0
            val input = object : Fixture("") {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (text.isNullOrEmpty()) clears++
                    return true
                }
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    adapter.updateSelection(5, 5, previousStart = 3, previousEnd = 3)
                    return false
                }
            }
            adapter = AndroidEditorConnection(initial, initial) { input }
            adapter.setComposingText("n")
            assertFalse(adapter.commitText("ni"))
            assertFalse(adapter.clearComposingText())
            assertEquals(0, clears)
        }
    }

    @Test fun rejectedUpdateStillAllowsOneCancellationOfAnEarlierPreedit() {
        for (rejectCommit in listOf(false, true)) {
            val writes = mutableListOf<String>()
            val input = object : Fixture("") {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    writes += text.toString()
                    return text != "ni"
                }
                override fun commitText(text: CharSequence?, newCursorPosition: Int) = false
            }
            val adapter = AndroidEditorConnection { input }
            adapter.setComposingText("n")
            if (rejectCommit) assertFalse(adapter.commitText("你")) else adapter.setComposingText("ni")
            assertTrue(adapter.clearComposingText())
            assertFalse(adapter.clearComposingText())
            assertEquals(if (rejectCommit) listOf("n", "") else listOf("n", "ni", ""), writes)
        }
    }

    @Test fun subtypeDuringPreeditPreservesOnlyAnAcceptedSpanOnTheSameEdit() {
        for (change in listOf("accepted", "rejected", "firstRejected", "lost", "rebound", "moved", "cancelled")) {
            lateinit var adapter: AndroidEditorConnection
            var clears = 0
            var bound = true
            val input = object : Fixture("") {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (text.isNullOrEmpty()) { clears++; return true }
                    if (text == "n") return true
                    adapter.cancelForSubtypeChange()
                    when (change) {
                        "lost" -> throw IllegalStateException()
                        "rebound" -> bound = false
                        "moved" -> adapter.updateSelection(4, 7)
                        "cancelled" -> adapter.cancelPendingEditorWork()
                    }
                    adapter.cancelForSubtypeChange()
                    return change != "rejected" && change != "firstRejected"
                }
            }
            adapter = AndroidEditorConnection(0, 0) { input.takeIf { bound } }
            if (change != "firstRejected") adapter.setComposingText("n")
            adapter.setComposingText("ni")
            bound = true
            val owned = change == "accepted" || change == "rejected"
            assertEquals(change, owned, adapter.clearComposingText())
            assertFalse(adapter.clearComposingText())
            assertEquals(change, if (owned) 1 else 0, clears)
        }
    }

    @Test fun synchronousMoveDuringPreeditCancelsThePendingReplacement() {
        lateinit var adapter: AndroidEditorConnection
        var writes = 0
        val input = object : Fixture("") {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                writes++
                assertEquals(CursorUpdate.MOVED, adapter.updateSelection(2, 5, previousStart = 0, previousEnd = 0))
                return true
            }
        }
        adapter = AndroidEditorConnection(0, 0) { input }
        adapter.setComposingText("n")
        assertFalse(adapter.clearComposingText())
        assertEquals(1, writes)
    }

    @Test fun backspaceDoesNotFollowARebindDuringInvalidation() {
        for (start in listOf(0, 1)) {
            val old = Fixture("")
            val replacement = Fixture("")
            var current = old
            AndroidEditorConnection(start, 1, onContextInvalidated = { current = replacement }) { current }
                .deleteBeforeCursor()
            for (editor in listOf(old, replacement)) {
                assertEquals(0, editor.reads)
                assertEquals(0, editor.commits + editor.deletes + editor.keys)
            }
        }
    }

    @Test fun reconversionRechecksBindingAtEachBatchStepAndAlwaysEndsTheBatch() {
        for (detachAt in listOf("begin", "region", "end")) {
            var bound = true
            val input = object : Fixture("") {
                override fun beginBatchEdit(): Boolean {
                    if (detachAt == "begin") bound = false
                    return true
                }
                override fun setComposingRegion(start: Int, end: Int): Boolean {
                    if (detachAt == "region") bound = false
                    return true
                }
                override fun endBatchEdit(): Boolean {
                    if (detachAt == "end") bound = false
                    return super.endBatchEdit()
                }
            }
            val adapter = AndroidEditorConnection(0, 0) { input.takeIf { bound } }
            assertTrue(adapter.commitText("x"))
            adapter.updateSelection(1, 1, previousStart = 0, previousEnd = 0)
            assertFalse(adapter.reopenCommittedText("x"))
            assertEquals(1, input.batchEnds)
            assertEquals(if (detachAt == "begin") 0 else 1, input.reads)
        }
    }

    @Test fun throwingCompositionAndActionCallsInvalidateWithoutEscaping() {
        val operations: List<Pair<String, (AndroidEditorConnection) -> Unit>> = listOf(
            "compose" to { it.setComposingText("fixture") },
            "finish" to { it.finishComposingText() },
            "clear" to { it.setComposingText("n"); assertFalse(it.clearComposingText()) },
            "action" to { assertFalse(it.performEditorAction(1)) },
            "key" to { it.sendEnterKey() },
        )
        operations.forEach { (failure, operation) ->
            val connection = Fixture(failure)
            var invalidations = 0
            val adapter = AndroidEditorConnection(1, 3, onContextInvalidated = { invalidations++ }) { connection }
            operation(adapter)
            assertNull(adapter.selectedLength())
            assertTrue(invalidations > 0)
        }
    }

    @Test fun throwingCommitReportsFailureWithoutReplayingText() {
        val connection = Fixture("commit")
        val commits = mutableListOf<String?>()
        val adapter = AndroidEditorConnection(0, 0, onCommitted = { commits += it }) { connection }

        assertFalse(adapter.commitText("fixture"))

        assertEquals(1, connection.commits)
        assertEquals(listOf<String?>(null), commits)
        assertFalse(adapter.reopenCommittedText("fixture"))
    }

    @Test fun supersededCommitCannotAnnounceItsResultOrDiscardTheNextSpan() {
        for (result in listOf(true, false, null)) {
            lateinit var editor: AndroidEditorConnection
            var notifications = 0
            val connection = object : Fixture("") {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    editor.setComposingText("m")
                    return result ?: throw IllegalStateException("Superseded edit")
                }
            }
            editor = AndroidEditorConnection(0, 0, onCommitted = { notifications++ }) { connection }
            val expected = if (result == true) CommitTextResult.ACCEPTED else CommitTextResult.UNKNOWN
            assertEquals(expected, editor.commitTextResult("x"))
            assertEquals(0, notifications)
            assertTrue(editor.clearComposingText())
            assertFalse(editor.clearComposingText())
        }
    }

    @Test fun editorActionExceptionOrRebindIsNotAnExplicitRejection() {
        val throwing = Fixture("action")
        assertEquals(CommitTextResult.UNKNOWN, AndroidEditorConnection { throwing }.performEditorActionResult(1))
        var current: InputConnection? = null
        val declined = object : Fixture("") {
            override fun performEditorAction(editorAction: Int): Boolean {
                current = throwing
                return false
            }
        }
        current = declined
        assertEquals(CommitTextResult.UNKNOWN, AndroidEditorConnection { current }.performEditorActionResult(1))
        assertEquals(CommitTextResult.REJECTED, AndroidEditorConnection { declined }.performEditorActionResult(1))
    }

    @Test fun enterKeyDoesNotCrossARebindDuringLocalInvalidation() {
        val old = Fixture("")
        val replacement = Fixture("")
        var current = old
        AndroidEditorConnection(onContextInvalidated = { current = replacement }) { current }.sendEnterKey()
        assertEquals(0, old.keys)
        assertEquals(0, replacement.keys)
    }

    @Test fun truncatedRegionalIndicatorRunDoesNotEraseHalfOfThePreviousFlag() {
        val connection = object : Fixture("") {
            override fun getTextBeforeCursor(length: Int, flags: Int) = "🇨".repeat(32)
        }
        var length = 0
        val editor = object : InputConnectionWrapper(connection, false) {
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                length = beforeLength
                return true
            }
        }
        AndroidEditorConnection(66, 66) { editor }.deleteBeforeCursor()
        assertEquals(2, length)
        AndroidEditorConnection(64, 64) { editor }.deleteBeforeCursor()
        assertEquals(4, length)
    }

    @Test fun failedCursorPlacementKeepsTheAcceptedPairAndInvalidatesItsContextOnce() {
        for (throws in listOf(false, true)) {
            val connection = object : Fixture(if (throws) "selection" else "") {
                override fun setSelection(start: Int, end: Int): Boolean {
                    super.setSelection(start, end)
                    return false
                }
            }
            var invalidations = 0
            val adapter = AndroidEditorConnection(0, 0, onContextInvalidated = { invalidations++ }) { connection }
            assertTrue(adapter.commitPairedText("()", 1))
            assertEquals(1, connection.commits)
            assertEquals(1, connection.selections)
            assertEquals(1, invalidations)
            assertFalse(adapter.reopenCommittedText("()"))
        }
    }

    @Test fun failedPairPlacementDoesNotInvalidateANestedCommit() {
        for (throws in listOf(false, true)) {
            lateinit var adapter: AndroidEditorConnection
            val connection = object : Fixture("") {
                override fun setSelection(start: Int, end: Int): Boolean {
                    adapter.updateSelection(start, end)
                    assertTrue(adapter.commitText("x"))
                    adapter.updateSelection(start + 1, start + 1, previousStart = start, previousEnd = end)
                    if (throws) throw IllegalStateException("Outer request interrupted")
                    return false
                }
            }
            adapter = AndroidEditorConnection(0, 0) { connection }
            assertTrue(adapter.commitPairedText("()", 1))
            assertEquals(2, connection.commits)
            assertTrue(adapter.reopenCommittedText("x"))
        }
    }

    @Test fun pairedCursorPlacementIsSkippedAfterTheBoundEditorChanges() {
        val old = Fixture("")
        val replacement = Fixture("")
        var current = old
        val adapter = AndroidEditorConnection(0, 0, onCommitted = { current = replacement }) { current }

        assertTrue(adapter.commitPairedText("[]", 1))

        assertEquals(1, old.commits)
        assertEquals(0, old.selections)
        assertEquals(0, replacement.selections)
    }

    @Test fun uncertainDeleteDoesNotReplayADeleteKey() {
        for (failure in listOf("before", "delete")) {
            val connection = Fixture(failure)
            AndroidEditorConnection(1, 1) { connection }.deleteBeforeCursor()
            assertEquals(0, connection.keys)
            assertEquals(if (failure == "delete") 1 else 0, connection.deletes)
        }
        val selected = Fixture("commit")
        AndroidEditorConnection(0, 1) { selected }.deleteBeforeCursor()
        assertEquals(1, selected.commits)
        assertEquals(0, selected.keys)
    }

    @Test fun unavailableCursorTextDelegatesOneBackspaceToTheEditor() {
        val connection = object : Fixture("") {
            override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? = null
        }

        AndroidEditorConnection(1, 1) { connection }.deleteBeforeCursor()

        assertEquals(listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { it to KeyEvent.KEYCODE_DEL },
            connection.keyEvents)
        assertEquals(0, connection.deletes)
    }

    @Test fun aCursorReadThatRebindsTheEditorCannotDispatchBackspace() {
        val replacement = Fixture("")
        for (text in listOf(null, "x")) {
            var current: InputConnection? = null
            val old = object : Fixture("") {
                override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? {
                    current = replacement
                    return text
                }
            }
            current = old

            AndroidEditorConnection(1, 1) { current }.deleteBeforeCursor()

            assertEquals(0, old.keys)
            assertEquals(0, old.deletes)
            assertEquals(0, replacement.keys)
            assertEquals(0, replacement.deletes)
        }
    }

    @Test fun aRejectedEditThatRebindsTheEditorCannotDispatchBackspace() {
        val replacement = Fixture("")
        for (selectionStart in listOf(0, 1)) {
            var current: InputConnection? = null
            val old = object : Fixture("") {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    current = replacement
                    return false
                }

                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    current = replacement
                    return false
                }
            }
            current = old

            AndroidEditorConnection(selectionStart, 1) { current }.deleteBeforeCursor()

            assertSame(replacement, current)
            assertEquals(0, old.keys)
            assertEquals(0, replacement.keys)
        }
    }

    @Test fun reconversionEndsOnlyAnOpenedBatchAndRejectsThrowingCalls() {
        for (failure in listOf("begin", "before", "region", "end")) {
            val connection = Fixture(failure)
            val adapter = AndroidEditorConnection(0, 0) { connection }
            assertTrue(adapter.commitText("x"))
            adapter.updateSelection(1, 1, previousStart = 0, previousEnd = 0)

            assertFalse(adapter.reopenCommittedText("x"))

            assertEquals(if (failure == "begin") 0 else 1, connection.batchEnds)
            assertFalse(adapter.reopenCommittedText("x"))
        }
    }

    @Test fun endingTheOutermostBatchNormallyReturnsFalseAndStillAllowsReconversion() {
        val connection = Fixture("")
        val adapter = AndroidEditorConnection(0, 0) { connection }
        assertTrue(adapter.commitText("x"))
        adapter.updateSelection(1, 1, previousStart = 0, previousEnd = 0)

        assertTrue(adapter.reopenCommittedText("x"))
        assertEquals(1, connection.batchEnds)
    }

    private open class Fixture(private val failure: String) : InputConnectionWrapper(null, false) {
        var commits = 0
        var selections = 0
        var deletes = 0
        var reads = 0
        val keyEvents = mutableListOf<Pair<Int, Int>>()
        val keys get() = keyEvents.size
        var batchEnds = 0
        private fun accept(operation: String): Boolean {
            if (failure == operation) throw IllegalStateException("Fixture editor failure")
            return true
        }
        override fun setComposingText(text: CharSequence?, newCursorPosition: Int) =
            accept(if (text.isNullOrEmpty()) "clear" else "compose")
        override fun finishComposingText() = accept("finish")
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            commits++
            return accept("commit")
        }
        override fun setSelection(start: Int, end: Int): Boolean {
            selections++
            return accept("selection")
        }
        override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence? {
            reads++
            accept("before")
            return "x"
        }
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            deletes++
            return accept("delete")
        }
        override fun sendKeyEvent(event: KeyEvent?): Boolean {
            requireNotNull(event)
            keyEvents.add(event.action to event.keyCode)
            return accept("key")
        }
        override fun performEditorAction(editorAction: Int) = accept("action")
        override fun beginBatchEdit() = accept("begin")
        override fun setComposingRegion(start: Int, end: Int) = accept("region")
        override fun endBatchEdit(): Boolean { batchEnds++; accept("end"); return false }
    }
}
