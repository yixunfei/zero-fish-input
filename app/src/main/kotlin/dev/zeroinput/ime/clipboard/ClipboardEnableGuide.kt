package dev.zeroinput.ime.clipboard

import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.R
import kotlin.math.roundToInt

/** Public reading material. The owner starts its existing authentication only after Continue. */
internal class ClipboardEnableGuide {
    private var showing: AlertDialog? = null
    val isShowing: Boolean get() = showing != null

    fun show(owner: View, attachedToIme: Boolean = false, onContinue: (() -> Unit)? = null) =
        showGuide(owner, attachedToIme, onContinue, privateDraft = false)

    fun showPrivateDraft(owner: View, attachedToIme: Boolean = false, onContinue: () -> Unit) =
        showGuide(owner, attachedToIme, onContinue, privateDraft = true)

    private fun showGuide(owner: View, attachedToIme: Boolean, onContinue: (() -> Unit)?, privateDraft: Boolean) {
        if (showing != null || !owner.isAttachedToWindow) return
        val context = owner.context
        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(if (privateDraft) R.string.private_draft_guide_title else R.string.clipboard_guide_title)
            .setMessage(if (privateDraft) R.string.private_draft_guide_text else R.string.clipboard_guide_text)
        if (onContinue == null) builder.setPositiveButton(android.R.string.ok, null)
        else builder.setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.clipboard_guide_continue, null)
        val dialog = builder.create()
        showing = dialog
        dialog.window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            if (attachedToIme) {
                // Keep the selected editor bound while the user reads.
                setType(WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG)
                addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                attributes = attributes.apply { token = owner.windowToken }
            }
        }
        try {
            dialog.show()
        } catch (_: WindowManager.BadTokenException) {
            showing = null
            return
        }
        if (!privateDraft) {
            val resources = context.resources
            val widthDp = minOf(720, resources.configuration.screenWidthDp)
            dialog.window?.setLayout((widthDp * resources.displayMetrics.density).roundToInt(),
                WindowManager.LayoutParams.MATCH_PARENT)
        }
        val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        positive.isAllCaps = false
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.filterTouchesWhenObscured = true
        var focusObserver: ViewTreeObserver? = null
        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { positive.isEnabled = it }
        dialog.setOnDismissListener {
            focusObserver?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focusListener)
            if (showing === dialog) showing = null
        }
        if (onContinue != null) positive.apply {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.isAllCaps = false
            filterTouchesWhenObscured = true
            if (!attachedToIme) {
                isEnabled = hasWindowFocus()
                focusObserver = viewTreeObserver.also { it.addOnWindowFocusChangeListener(focusListener) }
            }
            setOnClickListener {
                if (showing !== dialog || !owner.isAttachedToWindow) return@setOnClickListener
                if (!attachedToIme && !hasWindowFocus()) return@setOnClickListener
                close()
                onContinue()
            }
        }
    }

    fun close() {
        val old = showing
        showing = null
        old?.dismiss()
    }
}
