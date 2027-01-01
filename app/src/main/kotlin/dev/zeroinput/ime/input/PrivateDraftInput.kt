package dev.zeroinput.ime.input

import android.os.Handler
import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.AppGraph
import dev.zeroinput.ime.R
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.PrivateDraftAction
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.userdata.SecureClipboardVault
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong

internal fun isPrivateDraftDeviceAvailable(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
        context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == false

internal fun isPrivateDraftEditor(info: EditorInfo, privacy: SessionPrivacy, incognito: Boolean): Boolean {
    val type = info.inputType
    if (incognito || privacy.isSensitive || type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT ||
        info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0 ||
        type and InputType.TYPE_MASK_VARIATION !in ordinaryDraftVariations) return false
    return when (privacy.reason) {
        PrivacyReason.NONE, PrivacyReason.USER_DISABLED -> true
        PrivacyReason.EDITOR_REQUEST -> type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
        PrivacyReason.IDENTIFIER_FIELD -> info.usesAppCompletions()
        else -> false
    }
}

internal fun EditorInfo.usesAppCompletions(): Boolean =
    inputType and InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE != 0 ||
        inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_FILTER

private val ordinaryDraftVariations = setOf(
    InputType.TYPE_TEXT_VARIATION_NORMAL,
    InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
    InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
    InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
    InputType.TYPE_TEXT_VARIATION_FILTER,
)

internal fun privateDraftCommitMessage(result: CommitTextResult, saved: Boolean): Int? = when (result) {
    CommitTextResult.ACCEPTED -> null
    CommitTextResult.REJECTED -> if (saved) R.string.private_draft_saved_only else R.string.private_draft_commit_failed
    CommitTextResult.UNKNOWN -> if (saved) R.string.private_draft_saved_uncertain else R.string.private_draft_commit_uncertain
}

internal class PrivateDraftInput(
    private val graph: () -> AppGraph,
    private val main: Handler,
    private val canUse: (ZeroInputView) -> Boolean,
    private val commitTarget: (ZeroInputView) -> ((String) -> CommitTextResult)?,
    private val onSaved: () -> Unit,
    private val notify: (Int) -> Unit,
) : AutoCloseable {
    private val worker = BoundedExecutors.singleThread("zeroinput-private-draft", 1)
    private var view: ZeroInputView? = null
    @Volatile private var pending: PendingSave? = null
    private var pendingCommit: ((String) -> CommitTextResult)? = null
    private var finishing = false
    private var saveOnSubmit = true
    private val revision = AtomicLong()
    private var openedAt = -1L
    private var task: Future<*>? = null
    private val draft = LocalDraftInput(
        graph, { main.post(it) }, main::removeCallbacks,
        render = ::render,
        maxChars = SecureClipboardVault.MAX_VALUE_LENGTH,
        maskCommitted = true,
        onLengthLimit = { notify(R.string.draft_rejected_edit) },
        renderCaret = { view?.renderPrivateDraftCaret(it) },
    )

    private fun render(text: String, preedit: String, state: dev.zeroinput.ime.core.InputSessionState) {
        view?.renderPrivateDraft(text, text.isNotEmpty() || preedit.isNotEmpty(), state,
            busy = pending != null, showFull = draft.showFullPrivateDraft,
            canFinish = preedit.isNotBlank() || draft.hasNonBlankText, saveOnSubmit = saveOnSubmit)
    }

    fun open(owner: ZeroInputView, language: InputLanguage, options: ChineseInputOptions, resetEditor: () -> Unit = {}) {
        hide()
        val expected = revision.get()
        resetEditor()
        if (revision.get() != expected || !canUse(owner)) return
        view = owner
        openedAt = expected
        saveOnSubmit = graph().settings.savePrivateDraftOnSubmit
        draft.start(language, options.copy(keyboardLayout = ChineseKeyboardLayout.FULL,
            doublePinyinScheme = DoublePinyinScheme.OFF))
    }

    fun hide() {
        invalidate()
        releaseSave()
        view = null
        draft.close()
    }

    private fun releaseSave() {
        pending?.revoke()
        pending = null
        pendingCommit = null
        task?.cancel(false)
        task = null
        BoundedExecutors.purge(worker)
    }

    fun invalidate() { revision.incrementAndGet() }

    /** Revoke the editor target immediately. Once the worker owns the text, only
     * its receipt can tell us whether the append reached storage before revocation. */
    fun retainOnRepeatedSubtype(owner: ZeroInputView): Boolean {
        if (!current(owner, openedAt)) return false
        val request = pending ?: return true
        pendingCommit = null
        if (request.revoke()) {
            releaseSave()
            draft.refreshDisplay()
        }
        return true
    }

    fun type(action: KeyboardAction) {
        if (editable()) draft.handle(action)
    }

    fun command(command: InputCommand) {
        if (editable()) draft.command(command)
    }

    fun clearComposition(): Boolean = editable() && draft.clearComposition()

    fun toggleVisibility() {
        if (editable()) draft.togglePrivateDraftVisibility()
    }

    private fun editable(): Boolean = pending == null && view?.let(canUse) == true

    /** Synchronous transfer only. Keep the source open if conversion or the byte budget fails. */
    fun copyForEncryption(): CharArray? {
        val owner = view ?: return null
        if (finishing || !editable()) return null
        val expected = revision.get()
        finishing = true
        try {
            val value = draft.submittedChars() ?: return null
            if (current(owner, expected) && pending == null) {
                if (value.isEmpty() || dev.zeroinput.ime.textstego.StegoPastePolicy.accepts(
                        dev.zeroinput.ime.ui.StegoField.SECRET, java.nio.CharBuffer.wrap(value))) return value
                notify(R.string.cipher_draft_too_long)
            }
            value.fill('\u0000')
            return null
        } finally { finishing = false }
    }

    fun finish(action: PrivateDraftAction) {
        val owner = view ?: return
        if (finishing || !editable()) return
        finishing = true
        try {
            finishCurrent(owner, action, revision.get())
        } finally {
            finishing = false
        }
    }

    private fun current(owner: ZeroInputView, expected: Long) =
        view === owner && revision.get() == expected && canUse(owner)

    private fun finishCurrent(owner: ZeroInputView, action: PrivateDraftAction, expected: Long) {
        val commit = if (action == PrivateDraftAction.SAVE_AND_CLOSE) null else commitTarget(owner) ?: return
        val saveCopy = when (action) {
            PrivateDraftAction.SAVE_AND_CLOSE -> true
            PrivateDraftAction.SAVE_AND_SUBMIT -> graph().settings.savePrivateDraftOnSubmit
            PrivateDraftAction.SUBMIT_ONLY -> false
        }
        if (!saveCopy) {
            val value = draft.submittedText() ?: return
            if (value.isBlank() || !current(owner, expected)) return
            val edit = draft.editRevision
            val result = commit?.invoke(value) ?: return
            if (!current(owner, expected) || draft.editRevision != edit) return
            val message = privateDraftCommitMessage(result, saved = false)
            if (message == null) owner.returnToKeyboard() else notify(message)
            return
        }
        val vault = graph().secureClipboard
        val generation = vault.captureGeneration()
        val chars = draft.submittedChars() ?: return
        if (chars.all { it.isWhitespace() } || !current(owner, expected)) {
            chars.fill('\u0000')
            return
        }
        enqueue(vault, PendingSave(chars, submit = commit != null), commit, expected, generation)
    }

    private fun enqueue(vault: SecureClipboardVault, request: PendingSave,
                        commit: ((String) -> CommitTextResult)?, expectedRevision: Long, generation: Long) {
        pending = request
        pendingCommit = commit
        draft.refreshDisplay()
        if (pending !== request) return
        if (revision.get() != expectedRevision) {
            releaseSave()
            return
        }
        try {
            task = worker.submit {
                val chars = request.take() ?: return@submit
                val saved = try {
                    runCatching {
                        vault.addPrivateDraft(chars, generation) {
                            !request.revoked && pending === request && revision.get() == expectedRevision
                        }
                    }.isSuccess
                } finally {
                    chars.fill('\u0000')
                }
                main.post { finishSave(request, expectedRevision, generation, saved) }
            }
        } catch (_: RejectedExecutionException) {
            finishSave(request, expectedRevision, generation, saved = false)
        }
    }

    private fun finishSave(request: PendingSave, expectedRevision: Long, generation: Long, saved: Boolean) {
        if (pending !== request) return
        val commit = pendingCommit
        pendingCommit = null
        task = null
        val owner = view ?: return
        val vault = graph().secureClipboard
        if (!current(owner, expectedRevision) || generation != vault.captureGeneration()) {
            releaseSave()
            owner.closeAuxiliaryInput()
            return
        }
        if (!saved) {
            releaseSave()
            draft.refreshDisplay()
            if (current(owner, expectedRevision) && pending == null) notify(R.string.private_draft_save_failed)
            return
        }
        // Keep the save busy during commitText. A synchronous restart can open another draft on the same view.
        val result = if (request.revoked) null else commit?.invoke(draft.committedText())
        if (pending !== request) return
        if (!current(owner, expectedRevision) || generation != vault.captureGeneration()) {
            releaseSave()
            owner.closeAuxiliaryInput()
            return
        }
        if (result != null) privateDraftCommitMessage(result, saved = true)?.let(notify)
        else if (request.revoked) notify(if (request.submit) R.string.private_draft_saved_only else R.string.clipboard_import_saved)
        if (pending !== request) return
        pending = null
        owner.returnToKeyboard()
        onSaved()
    }

    override fun close() {
        hide()
        worker.shutdownNow()
    }

    private class PendingSave(private var chars: CharArray?, val submit: Boolean) {
        @Volatile var revoked = false
            private set

        @Synchronized fun take(): CharArray? = chars.also { chars = null }

        /** True only if this call cancelled the work before the worker took ownership. */
        @Synchronized fun revoke(): Boolean {
            revoked = true
            val queued = chars ?: return false
            queued.fill('\u0000')
            chars = null
            return true
        }
    }
}
