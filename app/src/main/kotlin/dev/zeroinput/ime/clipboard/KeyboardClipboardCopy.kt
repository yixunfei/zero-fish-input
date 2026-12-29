package dev.zeroinput.ime.clipboard

import android.os.Handler
import android.os.SystemClock
import android.text.InputType
import androidx.annotation.StringRes
import dev.zeroinput.ime.R
import dev.zeroinput.ime.clipboard.ClipboardImportRequest.Phase
import dev.zeroinput.ime.ui.ClipboardCopyUi
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.userdata.ClipboardFullException
import dev.zeroinput.userdata.SecureClipboardVault
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference

internal enum class ClipboardSaveOutcome(@StringRes val message: Int) {
    SAVED(R.string.clipboard_import_saved),
    FULL(R.string.secure_clipboard_full_manage),
    FAILED(R.string.operation_failed),
}

/** IME-owned selection snapshot. Only the system authentication detour may unbind it. */
internal class KeyboardClipboardCopy(
    private val main: Handler,
    private val worker: ExecutorService,
    private val vault: SecureClipboardVault,
    private val ownPackage: String,
    private val authenticate: ((AuthenticationGrant?) -> Unit) -> AutoCloseable,
    private val render: (ClipboardCopyUi?) -> Unit,
    private val onAuthenticated: () -> Unit,
    private val onAuthenticationFailed: () -> Unit,
    private val onSaved: (outcome: ClipboardSaveOutcome, enable: Boolean) -> Unit,
    private val postMain: (Runnable) -> Boolean = main::post,
    private val postDelayedMain: (Runnable, Long) -> Boolean = main::postDelayed,
) : AutoCloseable {
    private val pending = AtomicReference<Copy?>()
    private var authentication: AutoCloseable? = null
    private var settingsRevision = 0L
    private var closed = false
    val awaitingReturn: Boolean get() = pending.get()?.let { it.session == null } == true
    val isAuthenticating: Boolean get() = pending.get()?.draft?.phase == Phase.AUTHENTICATING
    val reviewEnablesVault: Boolean get() = pending.get()?.let { it.enable && it.draft.phase == Phase.REVIEW } == true

    fun offer(draft: ClipboardImportRequest, generation: Long, source: PasteEditorIdentity, session: Long, enabled: Boolean) {
        cancel()
        if (closed || generation != vault.captureGeneration()) {
            draft.close()
            return
        }
        val copy = Copy(draft, generation, source, session, enable = !enabled)
        pending.set(copy)
        if (!setDeadline(copy, SystemClock.elapsedRealtime() + 120_000L)) return
        render(ClipboardCopyUi.Review(draft.length, !enabled))
    }

    fun act(session: Long, source: PasteEditorIdentity) {
        val copy = current() ?: return
        if (copy.session != session || copy.source != source) { cancel(); return }
        when (copy.draft.phase) {
            Phase.REVIEW -> requestAuthentication(copy)
            Phase.AUTHORIZED -> save(copy)
            else -> Unit
        }
    }

    fun leaveEditor() {
        if (!awaitingReturn) cancel()
    }

    fun editorStarted(source: PasteEditorIdentity?) {
        val copy = current() ?: return
        if (!awaitingReturn || source == copy.source) return
        // The broker Activity has no editor. Android can still report its
        // TYPE_NULL window before showing the system credential prompt.
        val brokerWindow = isAuthenticating && source != null && source.packageName == ownPackage &&
            source.inputType == InputType.TYPE_NULL
        if (!brokerWindow && source?.packageName !in CREDENTIAL_PACKAGES) cancel()
    }

    fun bindReturnedEditor(session: Long, source: PasteEditorIdentity) {
        val copy = current() ?: return
        if (copy.draft.phase != Phase.AUTHORIZED || copy.session != null || copy.source != source) return
        copy.session = session
        render(ClipboardCopyUi.ConfirmSave)
    }

    fun selectionChanged() {
        if (!awaitingReturn) cancel()
    }

    fun cancel() {
        pending.getAndSet(null)?.let { dispose(it, renderEmpty = true) }
    }

    fun settingsChanged() {
        settingsRevision++
        cancel()
    }

    override fun close() {
        closed = true
        cancel()
    }

    private fun requestAuthentication(copy: Copy) {
        if (!copy.draft.beginAuthentication()) return
        copy.session = null
        if (!setDeadline(copy, SystemClock.elapsedRealtime() + 30_000L)) return
        render(ClipboardCopyUi.Authenticating)
        authentication = authenticate { grant ->
            if (current() !== copy) return@authenticate
            authentication = null
            if (grant == null || !copy.draft.authorize(grant.deadlineMillis)) {
                cancel()
                onAuthenticationFailed()
                return@authenticate
            }
            copy.grant = grant
            if (setDeadline(copy, grant.deadlineMillis)) onAuthenticated()
        }
    }

    private fun save(copy: Copy) {
        val grant = copy.grant ?: return
        if (!copy.draft.beginSave()) return
        copy.grant = null
        val receipt = SaveReceipt(copy.generation, settingsRevision, copy.enable)
        copy.receipt = receipt
        render(ClipboardCopyUi.Saving)
        try {
            worker.execute {
                val chars = copy.draft.copyChars()
                val outcome = if (chars == null) ClipboardSaveOutcome.FAILED else try {
                    vault.add("", chars, grant, copy.generation) {
                        copy.draft.isSaving() && SystemClock.elapsedRealtime() < copy.deadline
                    }
                    ClipboardSaveOutcome.SAVED
                } catch (_: ClipboardFullException) {
                    ClipboardSaveOutcome.FULL
                } catch (_: Exception) {
                    ClipboardSaveOutcome.FAILED
                } finally {
                    chars.fill('\u0000')
                }
                copy.draft.close()
                if (!postMain { completeSave(receipt, outcome) }) discardUndeliveredSave(copy)
            }
        } catch (_: RejectedExecutionException) {
            completeSave(receipt, ClipboardSaveOutcome.FAILED)
        }
    }

    private fun completeSave(receipt: SaveReceipt, outcome: ClipboardSaveOutcome) {
        if (closed || receipt.delivered) return
        receipt.delivered = true
        val current = pending.get()?.takeIf { it.receipt === receipt && pending.compareAndSet(it, null) }
        if (current != null) dispose(current, renderEmpty = true)
        // Dismissing the panel can revoke a queued write, but cannot undo an atomic commit.
        if (receipt.generation != vault.captureGeneration()) return
        if (current == null && outcome != ClipboardSaveOutcome.SAVED) return
        onSaved(outcome, outcome == ClipboardSaveOutcome.SAVED && receipt.enable && receipt.settings == settingsRevision)
    }

    private fun discardUndeliveredSave(copy: Copy) {
        pending.compareAndSet(copy, null)
        copy.draft.close()
        copy.grant = null
        copy.expiry?.let(main::removeCallbacks)
    }

    private fun dispose(copy: Copy, renderEmpty: Boolean) {
        copy.draft.close()
        copy.grant = null
        copy.expiry?.let(main::removeCallbacks)
        authentication?.close()
        authentication = null
        if (renderEmpty) render(null)
    }

    private fun current(): Copy? {
        val copy = pending.get() ?: return null
        if (SystemClock.elapsedRealtime() >= copy.deadline || copy.generation != vault.captureGeneration()) {
            if (pending.compareAndSet(copy, null)) dispose(copy, renderEmpty = true)
            return null
        }
        return copy
    }

    private fun setDeadline(copy: Copy, deadline: Long): Boolean {
        copy.deadline = deadline
        copy.expiry?.let(main::removeCallbacks)
        val expiry = Runnable { if (pending.compareAndSet(copy, null)) dispose(copy, renderEmpty = true) }
        copy.expiry = expiry
        val accepted = postDelayedMain(expiry, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        if (!accepted && pending.compareAndSet(copy, null)) dispose(copy, renderEmpty = true)
        return accepted
    }

    private class Copy(
        val draft: ClipboardImportRequest,
        val generation: Long,
        val source: PasteEditorIdentity,
        var session: Long?,
        val enable: Boolean,
    ) {
        var receipt: SaveReceipt? = null
        @Volatile var grant: AuthenticationGrant? = null
        @Volatile var deadline = 0L
        @Volatile var expiry: Runnable? = null
    }

    /** The main-thread completion can outlive its review without holding text, editor identity or a grant. */
    private class SaveReceipt(val generation: Long, val settings: Long, val enable: Boolean) {
        var delivered = false
    }

    private companion object {
        val CREDENTIAL_PACKAGES = setOf("com.android.systemui", "com.android.settings")
    }
}
