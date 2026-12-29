package dev.zeroinput.ime

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.dictionaries.DictionaryManagerActivity
import dev.zeroinput.ime.localmodel.LocalModelSettingsActivity
import dev.zeroinput.ime.settings.MainActivity

/** The IME owns eligibility and navigation. Confirmation can only request a settings page. */
internal class FeatureSetupPrompts : AutoCloseable {
    enum class Target(val title: Int, val message: Int, val action: Int) {
        AI(R.string.feature_setup_ai_title, R.string.feature_setup_ai_message, R.string.feature_setup_settings),
        HANDWRITING(R.string.feature_setup_handwriting_title, R.string.feature_setup_handwriting_message,
            R.string.feature_setup_resources),
        DICTATION(R.string.feature_setup_dictation_title, R.string.feature_setup_dictation_message,
            R.string.feature_setup_settings),
    }

    private var showing: AlertDialog? = null
    val isShowing: Boolean get() = showing?.isShowing == true

    fun show(owner: View, target: Target, isCurrent: () -> Boolean, onConfirmed: (Intent) -> Unit) {
        val token = owner.windowToken ?: return
        if (!owner.isShown || !isCurrent()) return
        close()
        val dialog = MaterialAlertDialogBuilder(owner.context)
            .setTitle(target.title)
            .setMessage(target.message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(target.action, null)
            .create()
        val window = dialog.window ?: return
        // A focusable dialog can restart the input session while the user decides.
        window.setType(WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
        window.attributes = window.attributes.apply { this.token = token }
        window.decorView.filterTouchesWhenObscured = true
        dialog.setCanceledOnTouchOutside(true)
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                if (showing === dialog) close()
            }
        }
        dialog.setOnDismissListener {
            owner.removeOnAttachStateChangeListener(listener)
            if (showing === dialog) showing = null
        }
        showing = dialog
        try {
            dialog.show()
        } catch (_: WindowManager.BadTokenException) {
            showing = null
            return
        }
        owner.addOnAttachStateChangeListener(listener)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            if (showing === dialog) close()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            filterTouchesWhenObscured = true
            setOnClickListener {
                if (showing !== dialog || !dialog.isShowing) return@setOnClickListener
                close()
                if (owner.isShown && owner.windowToken === token && isCurrent()) {
                    onConfirmed(destination(owner.context, target))
                }
            }
        }
    }

    private fun destination(context: Context, target: Target): Intent = when (target) {
        Target.AI -> Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_AI_SWITCH, true)
        Target.HANDWRITING -> Intent(context, DictionaryManagerActivity::class.java)
            .putExtra(DictionaryManagerActivity.EXTRA_HANDWRITING_RESOURCE, true)
        Target.DICTATION -> Intent(context, LocalModelSettingsActivity::class.java)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun dismissShowing(): Boolean {
        val visible = isShowing
        close()
        return visible
    }

    override fun close() {
        val previous = showing
        showing = null
        previous?.dismiss()
    }
}
