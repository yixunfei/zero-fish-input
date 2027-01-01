package dev.zeroinput.ime.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import dev.zeroinput.ime.core.CommitConfirmingEditorConnection
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.PanelEditorConnection
import dev.zeroinput.ime.core.ReconversionEditorConnection
import java.lang.ref.WeakReference

class AndroidEditorConnection(
    initialSelectionStart: Int = -1,
    initialSelectionEnd: Int = -1,
    private val onCommitted: (String?) -> Unit = {},
    private val onContextInvalidated: () -> Unit = {},
    private val confirmationGeneration: () -> Long = { 0L },
    private val onTextRejected: () -> Unit = onContextInvalidated,
    private val current: () -> InputConnection?,
) : CommitConfirmingEditorConnection, ReconversionEditorConnection, PanelEditorConnection {
    private val selection = EditorSelectionState(initialSelectionStart, initialSelectionEnd)
    private var committedConnection: InputConnection? = null
    private var reopening: EditorSelectionState.CommitRange? = null
    private var pendingConfirmation: CommitConfirmation? = null
    private var unconfirmedCommit = false
    private var expectedReceipt: EditorSelectionState.CommitRange? = null
    private var composingAfterCommit = 0
    // A refused clear remains retryable only on the connection that accepted the composing span.
    private var preeditOwner: WeakReference<InputConnection>? = null
    // A host callback may move the caret away and back, or start another edit on the same connection.
    private var editRevision = 0L
    private var lastEditBoundary = 0L
    private val expiryHandler by lazy(LazyThreadSafetyMode.NONE) { Handler(Looper.getMainLooper()) }
    private val expireConfirmation = Runnable { pendingConfirmation = null }

    fun selectedLength(): Int? = selection.selectedLength()

    internal fun updateSelection(start: Int, end: Int, composingStart: Int = -1, composingEnd: Int = -1,
        previousStart: Int = -1, previousEnd: Int = -1): CursorUpdate {
        val connection = current()
        if (connection == null) { cancelPendingEditorWork(); return CursorUpdate.IGNORED }
        val pending = pendingConfirmation
        if (pending != null && (pending.connection !== connection || pending.generation != confirmationGeneration())) {
            cancelPendingEditorWork()
        }
        val before = if (unconfirmedCommit) selection.reportedSelection() else null
        val update = selection.updated(start, end, composingStart, composingEnd, previousStart, previousEnd)
        val moved = update == CursorUpdate.MOVED
        if (moved) preeditOwner = null
        val confirmed = before != null && observeEdit(before, previousStart, previousEnd)
        if (confirmed && pending != null) {
            pending.observed = true
            completeConfirmation(pending)
        } else if (moved) {
            cancelPendingEditorWork()
        }
        if (moved) onContextInvalidated()
        return update
    }

    override fun setComposingText(text: String) {
        cancelPendingEditorWork()
        val revision = editRevision
        val previousOwner = preeditOwner
        preeditOwner = null
        if (unconfirmedCommit) composingAfterCommit = text.length
        committedConnection = null
        // Register the expected cursor/span before crossing the Binder call.
        // Editors are allowed to invoke updateSelection synchronously from
        // setComposingText; registering afterwards makes that callback look
        // like an external cursor move and drops the next key.
        selection.replaced(text.length, composing = true)
        val connection = current()
        val result = platformCall { connection?.setComposingText(text, 1) }
        // A subtype notification revokes learning but leaves this span in the editor.
        // A new edit, cursor move or rebind must still retire the old call.
        if (lastEditBoundary != revision) return
        if (result == true && connection != null && current() === connection) {
            if (selection.expectsPreedit()) {
                preeditOwner = previousOwner?.takeIf { it.get() === connection } ?: WeakReference(connection)
            }
        } else {
            // Explicit rejection leaves an earlier accepted span in place.
            preeditOwner = previousOwner?.takeIf {
                result == false && it.get() === connection && current() === connection && selection.restorePreeditAfterRejection()
            }
            composingAfterCommit = 0
            if (preeditOwner == null) selection.unknown()
            onContextInvalidated()
        }
    }

    override fun finishComposingText() {
        cancelPendingEditorWork()
        val revision = editRevision
        preeditOwner = null
        composingAfterCommit = 0
        selection.finishComposition()
        if (platformCall { current()?.finishComposingText() } != true && revision == editRevision) invalidateContext()
    }

    override fun clearComposingText(): Boolean = clearPreedit(allowRetry = false) == CommitTextResult.ACCEPTED

    override fun clearComposingTextResult(): CommitTextResult = clearPreedit(allowRetry = true)

    private fun clearPreedit(allowRetry: Boolean): CommitTextResult {
        cancelPendingEditorWork()
        // Without our own span Android replaces the host's selection. Consume before reentry.
        val owner = preeditOwner ?: return CommitTextResult.UNKNOWN
        val revision = editRevision
        preeditOwner = null
        composingAfterCommit = 0
        val connection = current()?.takeIf { it === owner.get() }
            ?: run { invalidateContext(); return CommitTextResult.UNKNOWN }
        committedConnection = null
        selection.replaced(0, composing = true)
        val cleared = platformCall { connection.setComposingText("", 1) }
        if (revision != editRevision) return CommitTextResult.UNKNOWN
        if (cleared != true || current() !== connection) {
            // A cursor report may already have consumed the attempted replacement.
            if (allowRetry && cleared == false && current() === connection && selection.restorePreeditAfterRejection()) {
                preeditOwner = owner
            } else selection.unknown()
            onContextInvalidated()
            return if (preeditOwner === owner && isCurrentEdit(connection, revision)) CommitTextResult.REJECTED
                else CommitTextResult.UNKNOWN
        }
        selection.finishComposition()
        val finished = platformCall { connection.finishComposingText() }
        if (revision != editRevision) return CommitTextResult.UNKNOWN
        if (finished == true && current() === connection) return CommitTextResult.ACCEPTED
        // The empty replacement was accepted. A failed finish cannot authorize another deletion.
        selection.unknown()
        onContextInvalidated()
        return CommitTextResult.UNKNOWN
    }

    override fun commitText(text: String): Boolean = commitTextResult(text) == CommitTextResult.ACCEPTED

    override fun commitTextResult(text: String): CommitTextResult = commit(text, trackContext = true)

    override fun commitTextWithConfirmation(text: String, onConfirmed: () -> Unit): CommitTextResult =
        commit(text, trackContext = true, onConfirmed = onConfirmed)

    /** Track the cursor without forwarding private panel values to ranking or announcements. */
    override fun commitPanelTextResult(text: String): CommitTextResult = commit(text, trackContext = false)

    fun commitPanelText(text: String): Boolean = commitPanelTextResult(text) == CommitTextResult.ACCEPTED

    private fun commit(text: String, trackContext: Boolean, onConfirmed: (() -> Unit)? = null,
        pairOffset: Int? = null): CommitTextResult {
        cancelPendingEditorWork()
        val connection = current() ?: run {
            invalidateContext()
            if (trackContext) onCommitted(null)
            return CommitTextResult.UNKNOWN
        }
        val pairStart = if (pairOffset != null) selection.insertionStart() else null
        val earlierCommitUnconfirmed = unconfirmedCommit
        // A pair moves the caret again and cannot confirm a learning receipt.
        reserveReceipt(if (pairOffset == null) text.length else 0)
        val pending = if (expectedReceipt != null && onConfirmed != null) {
            prepareConfirmation(connection, onConfirmed)
        } else null
        committedConnection = null
        // As with pre-edit updates, reserve the resulting cursor before the
        // platform callback can arrive.  A rejected commit invalidates the
        // prediction and forces the next interaction to re-anchor.
        selection.replaced(text.length, composing = false)
        // A synchronous restart must not clear the new selection using the previous span.
        val previousOwner = preeditOwner
        preeditOwner = null
        val revision = editRevision
        // Invalidate a failed dispatch below, after distinguishing it from a nested edit.
        val result = try {
            connection.commitText(text, 1)
        } catch (_: RuntimeException) {
            null
        }
        // A subtype notification revokes learning and follow-up actions but does not edit
        // the span. Only a definite refusal on the same edit can still be acted upon.
        if (revision != editRevision) {
            if (result == true) return CommitTextResult.ACCEPTED
            if (result == null || lastEditBoundary != revision || current() !== connection) return CommitTextResult.UNKNOWN
        }
        if (result == true) {
            // Dispatch succeeded even if a synchronous callback ended this session.
            // Never replay the edit or publish its text to the next session.
            if (current() !== connection) {
                invalidateContext()
                return CommitTextResult.ACCEPTED
            }
            if (trackContext) {
                committedConnection = connection
                onCommitted(text)
            }
            if (pending != null) {
                pending.dispatched = true
                completeConfirmation(pending)
            }
            if (pairStart != null && pairOffset != null && revision == editRevision) {
                positionPairCaret(connection, pairStart, text.length, pairOffset)
            }
            return CommitTextResult.ACCEPTED
        }
        val rejected = result == false && connection === current()
        preeditOwner = previousOwner?.takeIf {
            rejected && it.get() === connection && selection.restorePreeditAfterRejection()
        }
        if (rejected && !earlierCommitUnconfirmed) unconfirmedCommit = false
        val failure = invalidateContext(
            if (rejected && trackContext && pairOffset == null) onTextRejected else onContextInvalidated,
            keepCursor = preeditOwner != null,
        )
        if (trackContext && failure == editRevision) onCommitted(null)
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
        cancelPendingEditorWork()
        if (current() === pending.connection && confirmationGeneration() == pending.generation &&
            SystemClock.uptimeMillis() < pending.expiresAt) pending.onConfirmed()
    }

    override fun cancelPendingEditorWork() {
        revokePendingWork()
        lastEditBoundary = editRevision
    }

    internal fun cancelForSubtypeChange() = revokePendingWork()

    private fun revokePendingWork() {
        editRevision++
        reopening = null
        if (pendingConfirmation == null) return
        pendingConfirmation = null
        expiryHandler.removeCallbacks(expireConfirmation)
    }

    override fun commitPairedText(text: String, cursorOffset: Int): Boolean =
        commitPairedTextResult(text, cursorOffset) == CommitTextResult.ACCEPTED

    override fun commitPairedTextResult(text: String, cursorOffset: Int): CommitTextResult {
        if (text.isEmpty()) {
            cancelPendingEditorWork()
            return CommitTextResult.REJECTED
        }
        return commit(text, trackContext = true, pairOffset = cursorOffset)
    }

    private fun positionPairCaret(connection: InputConnection, start: Int, length: Int, offset: Int) {
        if (current() !== connection || !selection.hasCommitAt(start, length)) return
        val target = start + offset.coerceIn(0, length)
        selection.expectSelection(target)
        val revision = editRevision
        // A synchronous selection change or nested edit owns the new cursor.
        // platformCall already invalidates a throwing request if it is still current.
        if (platformCall { connection.setSelection(target, target) } == false && revision == editRevision) {
            invalidateContext()
        }
    }

    override fun invalidateReconversion() {
        reopening = null
        selection.invalidate()
        committedConnection = null
    }

    override fun reopenCommittedText(expectedText: String): Boolean {
        cancelPendingEditorWork()
        val connection = committedConnection
        val range = if (expectedText.length in 1..128) selection.verifiedRange(expectedText.length) else null
        // Consume the original authorization before callbacks can reenter or replace this edit.
        invalidateReconversion()
        if (range == null || connection == null || current() !== connection) {
            onContextInvalidated()
            return false
        }
        reopening = range
        var success = false
        try {
            onContextInvalidated()
            if (!canReopen(connection, range)) return false
            success = reopenInBatch(connection, expectedText, range) && canReopen(connection, range)
            if (success) preeditOwner = WeakReference(connection)
            return success
        } finally {
            // A nested edit owns its own cursor, confirmation and reconversion state.
            if (reopening === range) {
                reopening = null
                if (!success) invalidateContext()
            }
        }
    }

    private fun canReopen(connection: InputConnection, range: EditorSelectionState.CommitRange): Boolean =
        reopening === range && current() === connection

    private fun reopenInBatch(connection: InputConnection, expected: String,
        range: EditorSelectionState.CommitRange): Boolean {
        try {
            if (!connection.beginBatchEdit()) return false
            try {
                if (!canReopen(connection, range)) return false
                val before = connection.getTextBeforeCursor(expected.length, 0) ?: return false
                if (!canReopen(connection, range) || before.length != expected.length) return false
                // A host-owned CharSequence may throw or synchronously change the editor.
                // Never materialize an oversized or styled reply as a String.
                for (index in expected.indices) {
                    if (!canReopen(connection, range) || before[index] != expected[index]) return false
                }
                if (!canReopen(connection, range)) return false
                selection.reopened(range)
                return connection.setComposingRegion(range.start, range.end) && canReopen(connection, range)
            } finally {
                // Always balance the opened batch on its original connection. Outermost end can return false.
                connection.endBatchEdit()
            }
        } catch (_: RuntimeException) {
            return false
        }
    }

    override fun deleteWithoutReading() = dispatchKey(KeyEvent.KEYCODE_DEL)

    override fun deleteBeforeCursor() {
        if (selection.requiresHostBackspace()) {
            dispatchKey(KeyEvent.KEYCODE_DEL)
            return
        }
        val selected = selection.acknowledgedSelection()
        val connection = current()
        val cursor = selection.acknowledgedCursor()
        // Keep the cursor prediction until dispatch so an unchanged notification during the
        // read is distinguishable from a move. A new interaction owns its own prediction.
        val revision = invalidateContext(keepCursor = true)
        if (connection == null || !isCurrentEdit(connection, revision)) return
        // deleteSurroundingText excludes the selection, so it would delete
        // unrelated text before it. Replace the acknowledged selection directly.
        if (selected != null) {
            selection.unknown()
            // Hide the old range during dispatch. Only two explicit rejections on the
            // unchanged editor leave it available for the next user action.
            if (platformCall { connection.commitText("", 1) } != false || !isCurrentEdit(connection, revision)) return
            if (sendKey(connection, KeyEvent.KEYCODE_DEL) != false || !isCurrentEdit(connection, revision)) return
            selection.updated(selected.start, selected.end, selected.composingStart, selected.composingEnd)
            return
        }
        val deletion = try {
            val limit = UnicodeDeletionBoundary.LOOKBEHIND_LIMIT
            val before = connection.getTextBeforeCursor(limit, InputConnection.GET_TEXT_WITH_STYLES)
            if (!isCurrentEdit(connection, revision)) return
            UnicodeDeletionBoundary.editorDeletion(before, cursor)
        } catch (_: RuntimeException) {
            // A host-provided CharSequence can fail when its text or spans are accessed.
            if (isCurrentEdit(connection, revision)) invalidateContext()
            return
        }
        if (!isCurrentEdit(connection, revision)) return
        selection.unknown()
        if (deletion == null || deletion.preferKey) {
            // A true result (or exception after an uncertain edit) must not be
            // followed by a second deletion. Only explicit rejection falls back.
            if (sendKey(connection, KeyEvent.KEYCODE_DEL) != false || deletion == null) return
            if (!isCurrentEdit(connection, revision)) return
            platformCall { connection.deleteSurroundingText(1, 0) }
            return
        }
        if (platformCall { connection.deleteSurroundingText(deletion.length, 0) } == false &&
            isCurrentEdit(connection, revision)) {
            sendKey(connection, KeyEvent.KEYCODE_DEL)
        }
    }

    override fun performEditorAction(actionId: Int): Boolean =
        performEditorActionResult(actionId) == CommitTextResult.ACCEPTED

    override fun performEditorActionResult(actionId: Int): CommitTextResult {
        val connection = current()
        val revision = invalidateContext(keepCursor = true)
        if (connection == null || !isCurrentEdit(connection, revision)) return CommitTextResult.UNKNOWN
        val result = platformCall { connection.performEditorAction(actionId) }
        if (result == true) return CommitTextResult.ACCEPTED
        if (result != false || !isCurrentEdit(connection, revision)) return CommitTextResult.UNKNOWN
        val rejection = invalidateContext()
        return if (isCurrentEdit(connection, rejection)) CommitTextResult.REJECTED else CommitTextResult.UNKNOWN
    }

    override fun sendEnterKey() = dispatchKey(KeyEvent.KEYCODE_ENTER)

    private fun isCurrentEdit(connection: InputConnection, revision: Long) =
        current() === connection && revision == editRevision

    private fun dispatchKey(keyCode: Int) {
        val connection = current()
        val revision = invalidateContext(keepCursor = true)
        if (connection == null || !isCurrentEdit(connection, revision)) return
        selection.unknown()
        sendKey(connection, keyCode)
    }

    private fun sendKey(connection: InputConnection, keyCode: Int): Boolean? {
        val revision = editRevision
        val accepted = platformCall { connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode)) }
        if (accepted != true || current() !== connection) return accepted
        // Balance the key on the same connection. A failing UP belongs to the original
        // gesture even if DOWN synchronously published a selection or started another edit.
        platformCall(revision) { connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode)) }
        return true
    }

    private fun invalidateContext(notify: () -> Unit = onContextInvalidated, keepCursor: Boolean = false): Long {
        cancelPendingEditorWork()
        val revision = editRevision
        expectedReceipt = null
        composingAfterCommit = 0
        if (keepCursor) selection.invalidate() else selection.unknown()
        committedConnection = null
        notify()
        return revision
    }

    /** Null distinguishes an uncertain throwing edit from a rejected Boolean edit. */
    private inline fun <T> platformCall(revision: Long = editRevision, operation: () -> T): T? {
        return try {
            operation()
        } catch (_: RuntimeException) {
            if (revision == editRevision) invalidateContext()
            null
        }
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
