package dev.zeroinput.ime.ai

import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ai.api.AiReference
import dev.zeroinput.ai.api.AiSkill
import dev.zeroinput.ime.R
import dev.zeroinput.ime.management.setEditorSaving
import dev.zeroinput.ime.ui.hasRejectedEdit
import dev.zeroinput.ime.ui.limitAiDraft
import java.util.UUID

// Existing entries must remain readable so the user can shorten them.
internal val AiSkill.excessContextChars: Int
    get() = (characterCount - AiReference.MAX_CONTEXT_CHARS).coerceAtLeast(0)

internal fun Context.skillLengthMessage(excess: Int): String =
    resources.getQuantityString(R.plurals.ai_skill_shorten, excess, excess)

internal enum class AiSkillSaveResult { SAVED, INVALID, NOT_SAVED, CONFLICT }

internal object AiSkillEditorDialog {
    fun show(context: Context, existing: AiSkill?, imported: AiSkillDocument.Draft?, allowed: () -> Boolean,
        save: (AiSkill, (AiSkillSaveResult) -> Unit) -> Unit): AlertDialog {
        fun input(hint: Int, value: String, limit: Int) = EditText(context).apply {
            setHint(hint); setText(value); maxLines = 6; isSaveEnabled = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            limitAiDraft(limit)
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val name = input(R.string.ai_skill_name, existing?.name ?: imported?.name.orEmpty(), 80)
        val description = input(R.string.ai_library_description, existing?.description ?: imported?.description.orEmpty(), 512)
        val instructions = input(R.string.ai_skill_instructions, existing?.instructions ?: imported?.instructions.orEmpty(), AiSkill.MAX_BYTES)
        val tools = input(R.string.ai_skill_required_tools, (existing?.requiredTools ?: imported?.tools.orEmpty()).joinToString("\n"), 1_552)
        val error = TextView(context).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        val fields = listOf(name, description, instructions, tools)
        fields.forEach { field ->
            field.doAfterTextChanged { if (error.text.isNotEmpty()) error.text = null }
        }
        val body = LinearLayout(context).apply {
            id = R.id.management_editor_fields
            orientation = LinearLayout.VERTICAL; isSaveEnabled = false
            val pad = (16 * resources.displayMetrics.density).toInt(); setPadding(pad, pad, pad, pad)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            addView(TextView(context).apply { setText(R.string.ai_skill_notice) })
            fields.forEach(::addView)
            addView(error)
        }
        val scroll = ScrollView(context).apply { addView(body) }
        val dialog = MaterialAlertDialogBuilder(context).setTitle(R.string.ai_skill_edit)
            .setView(scroll).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ai_library_save, null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { fields.forEach { it.text?.clear() }; body.removeAllViews() }
        dialog.show()
        val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { if (it.isEnabled) dialog.dismiss() }
        fun showError(message: String) {
            error.text = message
            scroll.post { if (dialog.isShowing) scroll.fullScroll(View.FOCUS_DOWN) }
        }
        fun complete(result: AiSkillSaveResult) {
            if (!dialog.isShowing) return
            if (result == AiSkillSaveResult.SAVED || !allowed()) { dialog.dismiss(); return }
            dialog.setEditorSaving(false)
            submit.setText(R.string.ai_library_save)
            if (result == AiSkillSaveResult.CONFLICT) {
                fields.forEach { it.isEnabled = false }
                submit.isEnabled = false
            }
            showError(context.getString(when (result) {
                AiSkillSaveResult.NOT_SAVED -> R.string.ai_library_not_saved
                AiSkillSaveResult.CONFLICT -> R.string.ai_library_save_conflict
                else -> R.string.ai_library_invalid
            }))
        }
        submit.setOnClickListener {
            if (!dialog.isShowing || !it.isEnabled) return@setOnClickListener
            if (!allowed()) { dialog.dismiss(); return@setOnClickListener }
            fields.firstOrNull(EditText::hasRejectedEdit)?.let {
                it.requestFocus()
                return@setOnClickListener
            }
            val value = runCatching { AiSkill(existing?.id ?: UUID.randomUUID().toString(), name.text.toString().trim(),
                description.text.toString().trim(), instructions.text.toString().trim(),
                tools.text.toString().lines().map(String::trim).filter(String::isNotEmpty)) }.getOrNull()
            when {
                value == null || !value.instructions.hasSkillInstructions() -> showError(context.getString(R.string.ai_library_invalid))
                value.excessContextChars > 0 -> showError(context.skillLengthMessage(value.excessContextChars))
                else -> {
                    error.text = null
                    dialog.setEditorSaving(true)
                    save(value, ::complete)
                }
            }
        }
        return dialog
    }
}
