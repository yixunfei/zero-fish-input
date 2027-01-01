package dev.zeroinput.ime.core

interface EditorConnection {
    fun setComposingText(text: String)

    fun finishComposingText()

    /**
     * Removes the current composing span without committing its pre-edit
     * contents.  Android's [finishComposingText] alone makes the pre-edit
     * text permanent, which is not what an IME reset/cancel operation wants.
     */
    fun clearComposingText(): Boolean {
        setComposingText("")
        finishComposingText()
        return true
    }

    /** Only a refused replacement of a still-owned preedit can be retried. */
    fun clearComposingTextResult(): CommitTextResult =
        if (clearComposingText()) CommitTextResult.ACCEPTED else CommitTextResult.REJECTED

    /** Reports the adapter's result for this commit. A remote connection can acknowledge dispatch first. */
    fun commitText(text: String): Boolean

    /** An uncertain platform edit must not be replayed, even when it returned no acknowledgement. */
    fun commitTextResult(text: String): CommitTextResult =
        if (commitText(text)) CommitTextResult.ACCEPTED else CommitTextResult.REJECTED

    /**
     * Commits a pair and positions the cursor after [cursorOffset] code units.
     * Simple editor adapters can fall back to a contiguous commit; Android's
     * adapter provides the cursor placement when the editor acknowledges it.
     */
    fun commitPairedText(text: String, cursorOffset: Int): Boolean = commitText(text)

    fun commitPairedTextResult(text: String, cursorOffset: Int): CommitTextResult =
        if (commitPairedText(text, cursorOffset)) CommitTextResult.ACCEPTED else CommitTextResult.REJECTED

    fun deleteBeforeCursor()

    /** Delete in a sensitive editor without requesting surrounding text. */
    fun deleteWithoutReading() = deleteBeforeCursor()

    fun performEditorAction(actionId: Int): Boolean

    /** Only an explicit rejection permits a subsequent Enter key. */
    fun performEditorActionResult(actionId: Int): CommitTextResult =
        if (performEditorAction(actionId)) CommitTextResult.ACCEPTED else CommitTextResult.REJECTED

    fun sendEnterKey()
}

/** Direct panel edits never feed the editor's prediction, learning or announcement context. */
interface PanelEditorConnection : EditorConnection {
    fun commitPanelTextResult(text: String): CommitTextResult
}

/** A remote adapter can dispatch an edit before it can confirm the change for learning. */
interface CommitConfirmingEditorConnection : EditorConnection {
    fun commitTextWithConfirmation(text: String, onConfirmed: () -> Unit): CommitTextResult

    /** Revoke outstanding confirmations and editor work without editing text or moving the selection. */
    fun cancelPendingEditorWork()
}

enum class CommitTextResult { ACCEPTED, REJECTED, UNKNOWN }
