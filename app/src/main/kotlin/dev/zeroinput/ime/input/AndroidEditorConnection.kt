package dev.zeroinput.ime.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import dev.zeroinput.ime.core.CommitConfirmingEditorConnection
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.ReconversionEditorConnection

class AndroidEditorConnection(
    initialSelectionStart: Int = -1,
    initialSelectionEnd: Int = -1,
    private val onCommitted: (String?) -> Unit = {},
    private val onContextInvalidated: () -> Unit = {},
    private val confirmationGeneration: () -> Long = { 0L },
    private val onTextRejected: () -> Unit = onContextInvalidated,
    private val current: () -> InputConnection?,
) : CommitConfirmingEditorConnection, ReconversionEditorConnection {
    private val selection = EditorSelectionState(initialSelectionStart, initialSelectionEnd)
    private var committedConnection: InputConnection? = null
    private var pendingConfirmation: CommitConfirmation? = null
    private var unconfirmedCommit = false
    private var expectedReceipt: EditorSelectionState.CommitRange? = null
    private var composingAfterCommit = 0
    private val expiryHandler by lazy(LazyThreadSafetyMode.NONE) { Handler(Looper.getMainLooper()) }
    private val expireConfirmation = Runnable { pendingConfirmation = null }

    fun selectedLength(): Int? = selection.selectedLength()

    fun updateSelection(start: Int, end: Int, composingStart: Int = -1, composingEnd: Int = -1,
        previousStart: Int = -1, previousEnd: Int = -1): Boolean {
        val connection = current()
        if (connection == null) { cancelCommitConfirmation(); return false }
        val pending = pendingConfirmation
        if (pending != null && (pending.connection !== connection || pending.generation != confirmationGeneration())) {
            cancelCommitConfirmation()
        }
        val before = if (unconfirmedCommit) selection.reportedSelection() else null
        val moved = selection.updated(start, end, composingStart, composingEnd, previousStart, previousEnd)
        val confirmed = before != null && observeEdit(before, previousStart, previousEnd)
        if (confirmed && pending != null) {
            pending.observed = true
            completeConfirmation(pending)
        } else if (moved) {
            cancelCommitConfirmation()
        }
        if (moved) onContextInvalidated()
        return moved
    }

    override fun setComposingText(text: String) {
        cancelCommitConfirmation()
        if (unconfirmedCommit) composingAfterCommit = text.length
        committedConnection = null
        // Register the expected cursor/span before crossing the Binder call.
        // Editors are allowed to invoke updateSelection synchronously from
        // setComposingText; registering afterwards makes that callback look
        // like an external cursor move and drops the next key.
        selection.replaced(text.length, composing = true)
        if (platformCall { current()?.setComposingText(text, 1) } != true) {
            composingAfterCommit = 0
            selection.unknown()
            onContextInvalidated()
        }
    }

    override fun finishComposingText() {
        cancelCommitConfirmation()
        composingAfterCommit = 0
        selection.finishComposition()
        if (platformCall { current()?.finishComposingText() } != true) invalidateContext()
    }

    override fun clearComposingText(): Boolean {
        cancelCommitConfirmation()
        composingAfterCommit = 0
        val connection = current() ?: run { invalidateContext(); return false }
        committedConnection = null
        selection.replaced(0, composing = true)
        if (platformCall { connection.setComposingText("", 1) } != true) {
            selection.unknown()
            onContextInvalidated()
            return false
        }
        selection.finishComposition()
        if (platformCall { connection.finishComposingText() } == true) return true
        selection.unknown()
        onContextInvalidated()
        return false
    }

    override fun commitText(text: String): Boolean = commitTextResult(text) == CommitTextResult.ACCEPTED

    override fun commitTextResult(text: String): CommitTextResult = commit(text, trackContext = true)

    override fun commitTextWithConfirmation(text: String, onConfirmed: () -> Unit): CommitTextResult =
        commit(text, trackContext = true, onConfirmed = onConfirmed)

    /** Track the cursor without forwarding private panel values to ranking or announcements. */
    fun commitPanelTextResult(text: String): CommitTextResult = commit(text, trackContext = false)

    fun commitPanelText(text: String): Boolean = commitPanelTextResult(text) == CommitTextResult.ACCEPTED

    private fun commit(text: String, trackContext: Boolean, onConfirmed: (() -> Unit)? = null): CommitTextResult {
        cancelCommitConfirmation()
        val connection = current()
        val earlierCommitUnconfirmed = unconfirmedCommit
        if (connection != null) reserveReceipt(text.length)
        val pending = if (connection != null && expectedReceipt != null && onConfirmed != null) {
            prepareConfirmation(connection, onConfirmed)
        } else null
        committedConnection = null
        // As with pre-edit updates, reserve the resulting cursor before the
        // platform callback can arrive.  A rejected commit invalidates the
        // prediction and forces the next interaction to re-anchor.
        selection.replaced(text.length, composing = false)
        val result = platformCall { connection?.commitText(text, 1) }
        if (result == true) {
            if (trackContext) {
                committedConnection = connection
                onCommitted(text)
            }
            if (pending != null) {
                pending.dispatched = true
                completeConfirmation(pending)
            }
            return CommitTextResult.ACCEPTED
        }
        val rejected = result == false && connection === current()
        if (rejected && !earlierCommitUnconfirmed) unconfirmedCommit = false
        invalidateContext(if (rejected && trackContext) onTextRejected else onContextInvalidated)
        if (trackContext) onCommitted(null)
        return if (rejected) CommitTextResult.REJECTED else CommitTextResult.UNKNOWN
    }

    private fun reserveReceipt(length: Int) {
        // Two outstanding one-way commits can produce the same cursor update.
        // A later, observed preedit can establish a fresh replacement origin.
        expectedReceipt = if (unconfirmedCommit) null else selection.expectedCommitRange(length)
        unconfirmedCommit = true
        composingAfterCommit = 0
    }

    private fun observeEdit(before: EditorSelectionState.Selection, oldStart: Int, oldEnd: Int): Boolean {
        val confirmed = expectedReceipt?.let { selection.confirmsCommit(it, before, oldStart, oldEnd) } == true
        if (confirmed || composingAfterCommit > 0 &&
            selection.confirmsComposition(composingAfterCommit, before, oldStart, oldEnd)) {
            unconfirmedCommit = false
            expectedReceipt = null
            composingAfterCommit = 0
        }
        return confirmed
    }

    private fun prepareConfirmation(connection: InputConnection, onConfirmed: () -> Unit): CommitConfirmation? {
        val expiresAt = SystemClock.uptimeMillis() + COMMIT_CONFIRMATION_MILLIS
        val pending = CommitConfirmation(connection, confirmationGeneration(), expiresAt, onConfirmed)
        pendingConfirmation = pending
        if (expiryHandler.postAtTime(expireConfirmation, expiresAt)) return pending
        pendingConfirmation = null
        return null
    }

    private fun completeConfirmation(pending: CommitConfirmation) {
        if (pendingConfirmation !== pending || !pending.dispatched || !pending.observed) return
        cancelCommitConfirmation()
        if (current() === pending.connection && confirmationGeneration() == pending.generation &&
            SystemClock.uptimeMillis() < pending.expiresAt) pending.onConfirmed()
    }

    internal fun cancelCommitConfirmation() {
        if (pendingConfirmation == null) return
        pendingConfirmation = null
        expiryHandler.removeCallbacks(expireConfirmation)
    }

    override fun commitPairedText(text: String, cursorOffset: Int): Boolean =
        commitPairedTextResult(text, cursorOffset) == CommitTextResult.ACCEPTED

    override fun commitPairedTextResult(text: String, cursorOffset: Int): CommitTextResult {
        cancelCommitConfirmation()
        if (text.isEmpty()) return CommitTextResult.REJECTED
        val connection = current() ?: run {
            invalidateContext()
            onCommitted(null)
            return CommitTextResult.UNKNOWN
        }
        reserveReceipt(0)
        committedConnection = null
        val start = selection.insertionStart()
        selection.replaced(text.length, composing = false)
        val result = platformCall { connection.commitText(text, 1) }
        if (result != true) {
            selection.unknown()
            onContextInvalidated()
            onCommitted(null)
            return if (result == false) CommitTextResult.REJECTED else CommitTextResult.UNKNOWN
        }
        committedConnection = connection
        onCommitted(text)
        if (start != null && current() === connection && selection.hasCommitAt(start, text.length)) {
            val target = start + cursorOffset.coerceIn(0, text.length)
            selection.expectSelection(target)
            if (platformCall { connection.setSelection(target, target) } != true) {
                invalidateContext()
                // The text is already accepted. Caret support cannot undo it or
                // authorize callers to replay the insertion.
            }
        }
        return CommitTextResult.ACCEPTED
    }

    override fun invalidateReconversion() { selection.invalidate(); committedConnection = null }

    override fun reopenCommittedText(expectedText: String): Boolean {
        cancelCommitConfirmation()
        onContextInvalidated()
        if (expectedText.length !in 1..128) return false
        val range = selection.verifiedRange(expectedText.length) ?: return false
        val connection = current() ?: return false
        if (connection !== committedConnection) { invalidateReconversion(); return false }
        invalidateReconversion()
        if (platformCall { connection.beginBatchEdit() } != true) {
            invalidateContext()
            return false
        }
        val ended: Boolean
        val reopened = try {
            reopenWithinBatch(connection, expectedText, range)
        } finally {
            // false normally means the outermost batch ended; only an exception is failure.
            ended = platformCall { connection.endBatchEdit() } != null
            if (!ended) invalidateContext()
        }
        return reopened && ended
    }

    private fun reopenWithinBatch(connection: InputConnection, expectedText: String,
        range: EditorSelectionState.CommitRange): Boolean {
        val before = platformCall { connection.getTextBeforeCursor(expectedText.length, 0) }
        if (before == null || before.toString() != expectedText || current() !== connection) {
            invalidateContext()
            return false
        }
        selection.reopened(range)
        if (platformCall { connection.setComposingRegion(range.start, range.end) } == true) return true
        invalidateContext()
        return false
    }

    override fun deleteWithoutReading() {
        val connection = current() ?: return
        invalidateContext()
        if (connection === current()) sendKey(connection, KeyEvent.KEYCODE_DEL)
    }

    override fun deleteBeforeCursor() {
        cancelCommitConfirmation()
        val hasSelection = selection.selectedLength() != null
        val cursor = selection.acknowledgedCursor()
        onContextInvalidated()
        selection.unknown()
        val connection = current() ?: return
        // deleteSurroundingText excludes the selection, so it would delete
        // unrelated text before it. Replace the acknowledged selection directly.
        if (hasSelection) {
            // A throwing editor may already have applied the edit. Never replay it.
            if (platformCall { connection.commitText("", 1) } == false && current() === connection) {
                sendKey(connection, KeyEvent.KEYCODE_DEL)
            }
            return
        }
        val before = try {
            connection.getTextBeforeCursor(UnicodeDeletionBoundary.LOOKBEHIND_LIMIT, InputConnection.GET_TEXT_WITH_STYLES)
        } catch (_: RuntimeException) {
            invalidateContext()
            return
        }
        if (current() !== connection) return
        if (before == null) {
            // Let the editor decide what to delete when it cannot provide a boundary.
            sendKey(connection, KeyEvent.KEYCODE_DEL)
            return
        }
        val deleteLength = UnicodeDeletionBoundary.precedingLength(before,
            mayBeTruncated = cursor == null || cursor > before.length)
        if (deleteLength == 1 && UnicodeDeletionBoundary.prefersEditorDelete(before)) {
            // A true result (or exception after an uncertain edit) must not be
            // followed by a second deletion. Only explicit rejection falls back.
            if (sendKey(connection, KeyEvent.KEYCODE_DEL) != false) return
            if (current() !== connection) return
            platformCall { connection.deleteSurroundingText(1, 0) }
            return
        }
        if (platformCall { connection.deleteSurroundingText(deleteLength, 0) } == false && current() === connection) {
            sendKey(connection, KeyEvent.KEYCODE_DEL)
        }
    }

    override fun performEditorAction(actionId: Int): Boolean =
        performEditorActionResult(actionId) == CommitTextResult.ACCEPTED

    override fun performEditorActionResult(actionId: Int): CommitTextResult {
        cancelCommitConfirmation()
        val connection = current()
        onContextInvalidated()
        selection.invalidate()
        val result = platformCall { connection?.takeIf { it === current() }?.performEditorAction(actionId) }
        if (result == true) return CommitTextResult.ACCEPTED
        invalidateContext()
        return if (result == false && current() === connection) CommitTextResult.REJECTED else CommitTextResult.UNKNOWN
    }

    override fun sendEnterKey() {
        cancelCommitConfirmation()
        val connection = current()
        onContextInvalidated()
        selection.unknown()
        if (connection != null && current() === connection) sendKey(connection, KeyEvent.KEYCODE_ENTER)
    }

    private fun sendKey(connection: InputConnection, keyCode: Int): Boolean? {
        val accepted = platformCall { connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode)) }
        if (accepted != true) return accepted
        platformCall { connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode)) }
        return true
    }

    private fun invalidateContext(notify: () -> Unit = onContextInvalidated) {
        cancelCommitConfirmation()
        expectedReceipt = null
        composingAfterCommit = 0
        selection.unknown()
        committedConnection = null
        notify()
    }

    /** Null distinguishes an uncertain throwing edit from a rejected Boolean edit. */
    private inline fun <T> platformCall(operation: () -> T): T? = try {
        operation()
    } catch (_: RuntimeException) {
        invalidateContext()
        null
    }

    private class CommitConfirmation(
        val connection: InputConnection,
        val generation: Long,
        val expiresAt: Long,
        val onConfirmed: () -> Unit,
    ) {
        var dispatched = false
        var observed = false
    }

    private companion object { const val COMMIT_CONFIRMATION_MILLIS = 2_000L }
}
