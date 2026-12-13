package dev.zeroinput.ime.ui

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import dev.zeroinput.ai.api.*

/** Full, plain-text review of exactly the context the owner will submit. */
internal class AiContextView(context: Context) : LinearLayout(context) {
    var onHistory: (Long, Int, Boolean) -> Unit = { _, _, _ -> }
    var onRecent: (Long) -> Unit = {}
    var onClear: (Long) -> Unit = {}
    var onRemove: (Long, Int) -> Unit = { _, _ -> }
    private var state = AiContextState()
    private var preview = false
    private var renderedState: AiContextState? = null
    private var renderedPreview = false

    init { orientation = VERTICAL; isSaveEnabled = false }

    fun closePreview() {
        if (!preview) return
        preview = false
        render(state)
    }

    fun render(value: AiContextState) {
        if (renderedState == value && renderedPreview == preview) return
        renderedState = value
        renderedPreview = preview
        state = value
        removeAllViews()
        if (value.latestTurnOmitted) addView(label(context.getString(R.string.ai_context_budget_warning)))
        if (value.messages.size == AiLimits.MAX_HISTORY_MESSAGES) {
            addView(label(resources.getQuantityString(R.plurals.ai_context_history_retention, AiLimits.MAX_HISTORY_MESSAGES, AiLimits.MAX_HISTORY_MESSAGES)))
        }
        val local = value.localMode
        addView(label(if (local) context.getString(R.string.ai_local_context_count, value.selectedHistory.size,
            AiReference.MAX_CONTEXT_MESSAGES, value.characterCount, value.characterLimit)
        else context.getString(R.string.ai_context_count, value.references.size,
            value.selectedHistory.size, value.characterCount, value.characterLimit)))
        addView(android.widget.HorizontalScrollView(context).apply {
            addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                val previewLabel = if (local) R.string.ai_local_context_preview else R.string.ai_context_preview
                addView(button(if (preview) R.string.ai_context_choose else previewLabel) {
                    preview = !preview; render(state)
                })
                if (!preview) {
                    addView(button(R.string.ai_context_recent) { onRecent(value.revision) })
                    val clearLabel = if (local) R.string.ai_local_context_clear else R.string.ai_context_clear
                    addView(button(clearLabel) { onClear(value.revision) })
                }
            })
        })
        value.workspace.persona?.let { persona ->
            addView(label(context.getString(R.string.ai_workspace_context)))
            addView(label(if (preview) listOf(persona.name, persona.description, persona.instructions)
                .filter(String::isNotBlank).joinToString("\n") else persona.name))
        }
        value.workspace.memories.forEachIndexed { index, memory ->
            addView(label(context.getString(R.string.ai_workspace_memory, index + 1)))
            addView(label(if (preview) memory.text else referencePreview(memory.text)))
        }
        value.workspace.skills.forEach { skill ->
            addView(label(context.getString(R.string.ai_workspace_skill, skill.name)))
            addView(label(if (preview) skill.description + "\n" + skill.instructions else referencePreview(skill.description)))
        }
        value.references.forEachIndexed { index, reference ->
            addView(label(if (reference.source == AiReference.Source.SUMMARY) context.getString(R.string.ai_workspace_summary_label)
                else context.getString(R.string.ai_reference_number, index + 1)))
            addView(label(if (preview) reference.text else referencePreview(reference.text)))
            if (!preview) addView(button(R.string.ai_context_remove) { onRemove(value.revision, index) })
        }
        value.messages.forEachIndexed { index, message ->
            if (preview && index !in value.selectedHistory) return@forEachIndexed
            val text = context.getString(if (message.role == AiRole.USER) R.string.ai_user_message
                else R.string.ai_assistant_message, message.content)
            if (preview) addView(label(text))
            else if (message.role != AiRole.SYSTEM) addView(MaterialCheckBox(context).apply {
                this.text = text
                isChecked = index in value.selectedHistory
                if (local && !isChecked) {
                    isEnabled = message.content.length <= value.characterLimit - value.characterCount &&
                        value.selectedHistory.size < AiReference.MAX_CONTEXT_MESSAGES
                }
                isSaveEnabled = false
                minHeight = dp(48)
                setOnCheckedChangeListener { _, checked ->
                    onHistory(value.revision, index, checked)
                    // Accepted edits synchronously replace the rows. A rejected edit leaves this row attached.
                    if (local && parent === this@AiContextView) isChecked = index in value.selectedHistory
                }
            })
        }
        val hint = if (local) R.string.ai_local_context_hint else R.string.ai_context_transient
        addView(label(context.getString(hint)).apply { textSize = 12f })
        if (value.workspace.characterCount == 0 && value.references.isEmpty() &&
            (if (preview) value.selectedHistory.isEmpty() else value.messages.isEmpty())) {
            addView(label(context.getString(if (local) R.string.ai_local_context_empty else R.string.ai_context_empty)))
        }
    }

    private fun label(value: String) = TextView(context).apply { text = value; textSize = 15f; isSaveEnabled = false }
    private fun button(value: Int, action: () -> Unit) = MaterialButton(context).apply {
        setText(value); isAllCaps = false; letterSpacing = 0f; minHeight = dp(48); setOnClickListener { action() }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
