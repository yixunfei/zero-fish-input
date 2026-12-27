package dev.zeroinput.ime.ui

import android.content.Context
import androidx.core.view.isNotEmpty
import android.widget.LinearLayout
import android.widget.TextView
import dev.zeroinput.ai.api.AiConversationSummary
import dev.zeroinput.ai.api.AiConversationSaveState

internal fun TextView.renderNewChatAction(state: AiConversationSaveState, compact: Boolean = false) {
    isEnabled = state != AiConversationSaveState.WAITING
    val label = when (state) {
        AiConversationSaveState.IDLE -> R.string.ai_new_conversation
        AiConversationSaveState.SAVING -> R.string.ai_new_after_save
        AiConversationSaveState.WAITING -> R.string.ai_waiting_to_start
        AiConversationSaveState.UNSAVED -> R.string.ai_discard_and_start
    }
    contentDescription = if (compact) context.getString(label) else null
    setText(if (!compact) label else when (state) {
        AiConversationSaveState.IDLE -> label
        AiConversationSaveState.SAVING -> R.string.ai_save_first_short
        AiConversationSaveState.WAITING -> R.string.ai_saving_short
        AiConversationSaveState.UNSAVED -> R.string.ai_discard_short
    })
}

internal class AiConversationListView(context: Context) : LinearLayout(context) {
    var onSelect: (String) -> Unit = {}
    var onDelete: (AiConversationSummary) -> Unit = {}
    var onRename: (AiConversationSummary) -> Unit = {}
    var onRefresh: () -> Unit = {}
    private var values = emptyList<AiConversationSummary>()
    private var current: String? = null
    private var pendingDelete: AiConversationSummary? = null
    private var revision = 0L
    var renameAllowed: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            pendingDelete = null
            rebuild()
        }
    private var saving = false
    private var loading = false
    private var failed = false

    init { orientation = VERTICAL; isSaveEnabled = false }

    fun render(values: List<AiConversationSummary>) {
        if (isNotEmpty() && this.values == values) return
        pendingDelete = null
        this.values = values
        rebuild()
    }
    fun current(id: String?) {
        if (isNotEmpty() && current == id && pendingDelete == null) return
        current = id
        pendingDelete = null
        rebuild()
    }
    fun status(saving: Boolean, loading: Boolean, failed: Boolean) {
        if (isNotEmpty() && this.saving == saving && this.loading == loading && this.failed == failed) return
        pendingDelete = null
        this.saving = saving; this.loading = loading; this.failed = failed
        rebuild()
    }

    fun cancelConfirmation() {
        if (pendingDelete == null) return
        pendingDelete = null
        rebuild()
    }

    override fun onDetachedFromWindow() {
        cancelConfirmation()
        super.onDetachedFromWindow()
    }

    private fun rebuild() {
        revision++
        removeAllViews()
        addView(TextView(context).apply {
            setText(when {
                !saving -> R.string.ai_conversations_temporary
                loading -> R.string.ai_conversations_loading
                failed -> R.string.ai_conversations_failed
                values.isEmpty() -> R.string.ai_conversations_empty
                else -> R.string.ai_conversations_saved
            })
        })
        if (failed) addView(button(context.getString(R.string.ai_conversations_retry), onRefresh))
        if (!saving || loading || failed) return
        values.forEach { value ->
            val confirming = pendingDelete == value
            addView(button(if (value.id == current) context.getString(R.string.ai_conversation_current, value.title)
                else value.title) {
                cancelConfirmation()
                onSelect(value.id)
            })
            addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                val rename = if (renameAllowed) R.string.ai_conversation_rename else R.string.ai_rename_after_queue
                addView(button(context.getString(rename)) {
                    cancelConfirmation()
                    onRename(value)
                }.apply { isEnabled = renameAllowed },
                    LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                addView(button(context.getString(if (confirming) R.string.ai_confirm_delete
                    else R.string.ai_delete_conversation)) {
                    if (confirming) { cancelConfirmation(); onDelete(value) }
                    else { pendingDelete = value; rebuild() }
                }.apply {
                    contentDescription = context.getString(
                        if (confirming) R.string.ai_confirm_delete_named else R.string.ai_delete_named, value.title)
                },
                    LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            })
        }
    }

    private fun button(label: String, action: () -> Unit): PanelButton {
        val token = revision
        return PanelButton(context).apply {
            text = label; isAllCaps = false; isSaveEnabled = false
            minHeight = (48 * resources.displayMetrics.density).toInt()
            setOnClickListener { if (isEnabled && revision == token) action() }
        }
    }
}
