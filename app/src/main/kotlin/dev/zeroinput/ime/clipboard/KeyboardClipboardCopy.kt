package dev.zeroinput.ime.clipboard

import android.os.Handler
import android.os.SystemClock
import android.text.InputType
import dev.zeroinput.ime.clipboard.ClipboardImportRequest.Phase
import dev.zeroinput.ime.ui.ClipboardCopyUi
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.userdata.SecureClipboardVault
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference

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
    private val onSaved: (success: Boolean, enable: Boolean) -> Unit,
    private val postMain: (Runnable) -> Boolean = main::post,
    private val postDelayedMain: (Runnable, Long) -> Boolean = main::postDelayed,
) {
    private val pending = AtomicReference<Copy?>()
    private var authentication: AutoCloseable? = null
    val awaitingReturn: Boolean get() = pending.get()?.let { it.session == null } == true
    val isAuthenticating: Boolean get() = pending.get()?.draft?.phase == Phase.AUTHENTICATING
    val reviewEnablesVault: Boolean get() = pending.get()?.let { it.enable && it.draft.phase == Phase.REVIEW } == true

    fun offer(draft: ClipboardImportRequest, generation: Long, source: PasteEditorIdentity, session: Long, enabled: Boolean) {
        cancel()
        if (generation != vault.captureGeneration()) {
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
        render(ClipboardCopyUi.Saving)
        try {
            worker.execute {
                val chars = copy.draft.copyChars()
                val success = if (chars == null) false else try {
                    vault.add("", chars, grant, copy.generation) {
                        copy.draft.isSaving() && SystemClock.elapsedRealtime() < copy.deadline
                    }
                    true
                } catch (_: Exception) {
                    false
                } finally {
                    chars.fill('\u0000')
                }
                if (!postMain { completeSave(copy, success) }) discardUndeliveredSave(copy)
            }
        } catch (_: RejectedExecutionException) {
            completeSave(copy, false)
        }
    }

    private fun completeSave(copy: Copy, success: Boolean) {
        if (!pending.compareAndSet(copy, null)) return
        dispose(copy, renderEmpty = true)
        onSaved(success, success && copy.enable)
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
        @Volatile var grant: AuthenticationGrant? = null
        @Volatile var deadline = 0L
        @Volatile var expiry: Runnable? = null
    }

    private companion object {
        val CREDENTIAL_PACKAGES = setOf("com.android.systemui", "com.android.settings")
    }
}
