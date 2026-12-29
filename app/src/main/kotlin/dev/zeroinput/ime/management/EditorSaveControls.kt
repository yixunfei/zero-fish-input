package dev.zeroinput.ime.management

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import dev.zeroinput.ime.R

internal fun AlertDialog.bindEditorActions(save: () -> Unit) {
    window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    setOnShowListener {
        getButton(AlertDialog.BUTTON_POSITIVE).apply {
            filterTouchesWhenObscured = true
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { if (isShowing && it.isEnabled) save() }
        }
        // The default action posts a dismissal even if a save starts before its delivery.
        getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            if (isShowing && it.isEnabled) dismiss()
        }
    }
}

/** A pending save owns the displayed draft until the worker reports its outcome. */
internal fun AlertDialog.setEditorSaving(saving: Boolean) {
    if (!isShowing) return
    val fields = findViewById<ViewGroup>(R.id.management_editor_fields) ?: return
    fields.descendants.forEach {
        if (it is EditText || it is RadioButton || it is RadioGroup || it is Spinner) it.isEnabled = !saving
    }
    setCancelable(!saving)
    getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled = !saving
    getButton(AlertDialog.BUTTON_POSITIVE).apply {
        isEnabled = !saving
        setText(if (saving) R.string.management_editor_saving else R.string.save)
    }
}
