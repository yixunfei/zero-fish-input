package dev.zeroinput.ime.ui

import android.content.Context
import androidx.core.view.isGone
import androidx.core.view.isVisible
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.LinearLayout.HORIZONTAL
import android.widget.LinearLayout.VERTICAL
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import dev.zeroinput.ai.api.*

/** Full-screen user-authored chat. No editor insertion, page collection or clipboard ports. */
class AiAssistantPanelView(context: Context) : LinearLayout(context) {
    var onSubmit: (AiAction, String, String?) -> Unit = { _, _, _ -> }
    var onInterrupt: (AiAction, String, String?) -> Unit = { _, _, _ -> }
    var onQueueRetry: (Int) -> Unit = {}
    var onQueueEdit: (Int) -> Unit = {}
    var onQueueRemove: (Int) -> Unit = {}
    var onCapabilities: () -> Unit = {}
    var onContextLibrary: () -> Unit = {}
    var onCompact: () -> Unit = {}
    var onSkills: () -> Unit = {}
    var onToolTask: () -> Unit = {}
    var onLocalProgram: () -> Unit = {}
    var onLocalWorkflow: () -> Unit = {}
    var onNativeAssistant: () -> Unit = {}
    var onUndoCompaction: () -> Unit = {}
    var onCancel: () -> Unit = {}
    var onNewConversation: () -> Unit = {}
    var onDeviceAgent: () -> Unit = {}
    var onSettings: () -> Unit = {}
    var onModelSelected: (String) -> Unit = {}
    var onModelModeSelected: (Boolean) -> Unit = {}
    var onLocalModelSettings: () -> Unit = {}
    var onReasoningChanged: (AiReasoningMode) -> Unit = {}
    var onConversationsRequested: () -> Unit = {}
    var onConversationSelected: (String) -> Boolean = { false }
    var onConversationDeleted: (AiConversationSummary) -> Unit = {}
    var onConversationRename: (AiConversationSummary) -> Unit = {}
    var onContextAction: (AiContextCommand) -> Unit = {}
    private var allowed = false
    private var loadState = AiConversationLoadState.IDLE
    private var saveState = AiConversationSaveState.IDLE
    private var streaming = false
    private var action = AiAction.ASK
    private var reasoning = AiReasoningMode.DEFAULT
    private var thinkingVisible = true
    private val answer = StringBuilder()
    private val thoughts = StringBuilder()
    private val content = LinearLayout(context).apply { orientation = VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(24)) }
    private val navigation = LinearLayout(context)
    private val body = ScrollView(context).apply { id = R.id.ai_assistant_body; isFillViewport = true }
    private val composer = LinearLayout(context).apply { orientation = VERTICAL; setPadding(dp(12), 0, dp(12), 0) }
    private val queueRows = LinearLayout(context).apply { orientation = VERTICAL }
    private var queueBusy = false
    private var hasPendingPrompts = false
    private val readiness = label(14f).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val chatSettings = button(R.string.ai_chat_open_settings) { onSettings() }.apply { visibility = GONE }
    private val status = label(14f).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val workspace = button(R.string.ai_workspace_context) { onContextLibrary() }.apply { id = R.id.ai_workspace_context }
    private val skills = button(R.string.ai_workspace_skills) { onSkills() }
    private var messages = emptyList<AiMessage>()
    private val transcript = label(15f).apply { setTextIsSelectable(true) }
    private val currentQuestion = label(15f).apply { visibility = GONE }
    private val result = label(16f).apply { id = R.id.ai_assistant_result; setTextIsSelectable(true) }
    private val thinking = label(14f).apply { visibility = GONE }
    private val prompt = EditText(context).apply {
        id = R.id.ai_assistant_prompt
        hint = context.getString(R.string.ai_input_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        limitAiDraft(AiLimits.MAX_INPUT_CHARS)
        minLines = 1
        maxLines = 3
        isSaveEnabled = false
    }
    private fun submitDraft(sendDraft: (AiAction, String, String?) -> Unit) {
        val text = prompt.text.toString().trim()
        when {
            text.isBlank() -> prompt.error = context.getString(R.string.ai_input_required)
            localMode && text.length > LocalTextRequest.MAX_DRAFT_CHARS ->
                prompt.error = context.getString(R.string.ai_local_draft_too_long, LocalTextRequest.MAX_DRAFT_CHARS)
            localMode && '\u0000' in text -> prompt.error = context.getString(R.string.ai_local_draft_invalid)
            allowed -> {
                prompt.error = null
                sendDraft(action, text, if (action == AiAction.TRANSLATE) targetLanguage else null)
            }
        }
    }

    private val send = button(R.string.ai_submit) { submitDraft(onSubmit) }.apply { id = R.id.ai_assistant_send }
    private val interrupt = button(R.string.ai_queue_interrupt) { submitDraft(onInterrupt) }
        .apply { id = R.id.ai_assistant_interrupt; visibility = GONE }
    private val stop = button(R.string.ai_cancel) { onCancel() }.apply { id = R.id.ai_assistant_stop }
    private val model: MaterialButton = button(R.string.ai_switch_model) { modelMenu.show() }.apply {
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    private val modelMenu = AiModelMenu(model, { onModelSelected(it) }, { onSettings() },
        { onModelModeSelected(it) }, { onLocalModelSettings() })
    private val actionButton = button(R.string.ai_action_ask) { showActions() }
    private var targetLanguage = resources.getStringArray(R.array.ai_target_languages).first()
    private val targetButton: MaterialButton = button(R.string.ai_target_language_hint) {
        PopupMenu(context, targetButton).apply {
            val languages = resources.getStringArray(R.array.ai_target_languages)
            languages.forEachIndexed { index, language -> menu.add(0, index, index, language) }
            setOnMenuItemClickListener { item ->
                languages.getOrNull(item.itemId)?.let { targetLanguage = it; targetButton.text = it }
                true
            }
            show()
        }
    }.apply { visibility = GONE; text = targetLanguage }
    private val reasoningButton: MaterialButton = button(R.string.ai_reasoning_default) {
        if (!localMode) {
            reasoning = AiReasoningMode.entries[(reasoning.ordinal + 1) % AiReasoningMode.entries.size]
            reasoningButtonText()
            onReasoningChanged(reasoning)
        }
    }
    private val newChat = button(R.string.ai_new_conversation) { onNewConversation() }
    private val history = AiConversationListView(context).apply {
        visibility = GONE
        onSelect = { if (onConversationSelected(it)) visibility = GONE }
        onDelete = { onConversationDeleted(it) }
        onRename = { onConversationRename(it) }
        onRefresh = { onConversationsRequested() }
    }
    private val contextRows = AiContextView(context).apply {
        visibility = GONE
        onHistory = { revision, index, included -> onContextAction(AiContextCommand.History(revision, index, included)) }
        onRecent = { onContextAction(AiContextCommand.Recent(it)) }
        onClear = { onContextAction(AiContextCommand.Clear(it)) }
        onRemove = { revision, index -> onContextAction(AiContextCommand.Remove(revision, index)) }
    }
    private val compact = button(R.string.ai_workspace_compact) { onCompact() }.apply { isEnabled = false }
    private val undoCompaction = button(R.string.ai_workspace_undo) { onUndoCompaction() }.apply { isEnabled = false }
    private val contextTools = row(compact, undoCompaction).apply { visibility = GONE }

    private val contextButton = button(R.string.ai_context_title) {
        contextRows.isVisible = contextRows.isGone
        contextTools.isVisible = contextRows.isVisible && !localMode
    }
    private val localTools = label(14f).apply {
        setText(R.string.ai_local_tools)
        androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
    }
    private val localProgramButton = button(R.string.ai_local_program) { onLocalProgram() }.apply {
        id = R.id.ai_assistant_local_program
        isEnabled = false
    }
    private val localWorkflowButton = button(R.string.ai_local_workflow) { onLocalWorkflow() }.apply {
        id = R.id.ai_assistant_local_workflow
        isEnabled = false
    }

    init {
        orientation = VERTICAL
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        body.addView(content)
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(composer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        content.addView(label(24f).apply { setText(R.string.ai_assistant_title) })
        content.addView(navigation.apply {
            orientation = HORIZONTAL
            listOf(
                button(R.string.ai_assistant_chat) {}.apply { isEnabled = false },
                button(R.string.ai_assistant_device) { onDeviceAgent() }.apply { id = R.id.ai_assistant_device },
                button(R.string.ai_assistant_settings) { onSettings() },
            ).forEach { addView(it.apply { maxLines = 2 }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)) }
        })
        content.addView(button(R.string.ai_capabilities) { onCapabilities() })
        content.addView(workspace)
        content.addView(skills)
        content.addView(button(R.string.ai_tool_task) { onToolTask() })
        content.addView(button(R.string.ai_native_assistant) { onNativeAssistant() })
        content.addView(localTools)
        content.addView(localProgramButton)
        content.addView(localWorkflowButton)
        content.addView(row(
            newChat,
            button(R.string.ai_conversations_title) {
                history.isVisible = history.isGone
                if (history.isVisible) onConversationsRequested() else history.cancelConfirmation()
            },
            contextButton,
        ))
        content.addView(history)
        content.addView(contextRows)
        content.addView(contextTools)
        content.addView(transcript)
        content.addView(currentQuestion)
        content.addView(thinking)
        content.addView(result)
        content.addView(status)
        content.addView(queueRows)
        composer.addView(LinearLayout(context).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(readiness, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(chatSettings, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        })
        composer.addView(prompt)
        content.addView(model, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        content.addView(row(actionButton, targetButton, reasoningButton))
        composer.addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            addView(send, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(interrupt, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(stop, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        })
        updateActions()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        prompt.maxLines = if (View.MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom < dp(400)) 1 else 3
        val stacked = resources.configuration.fontScale > 1.3f && View.MeasureSpec.getSize(widthMeasureSpec) < dp(480)
        if ((navigation.orientation == VERTICAL) != stacked) {
            navigation.orientation = if (stacked) VERTICAL else HORIZONTAL
            for (index in 0 until navigation.childCount) {
                val child = navigation.getChildAt(index)
                val params = child.layoutParams as LayoutParams
                params.width = if (stacked) LayoutParams.MATCH_PARENT else 0
                params.weight = if (stacked) 0f else 1f
                child.layoutParams = params
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun ready(message: String, allowed: Boolean, showThinking: Boolean, showSettings: Boolean = false,
        canChooseModel: Boolean = allowed) {
        if (readiness.text != message) readiness.text = message
        chatSettings.isVisible = showSettings
        this.allowed = allowed
        modelChoiceAvailable = canChooseModel
        thinkingVisible = showThinking
        thinking.visibility = if (showThinking && thoughts.isNotEmpty()) VISIBLE else GONE
        updateActions()
    }

    fun enableLocalTools(enabled: Boolean) {
        localTools.setText(if (enabled) R.string.ai_local_tools_available else R.string.ai_local_tools)
        localProgramButton.isEnabled = enabled
        localWorkflowButton.isEnabled = enabled
    }

    /** Only dispatched prompts belong in the transcript. Queued drafts have their own rows. */
    fun beginTurn(question: String) {
        currentQuestion.text = context.getString(R.string.ai_user_message, question)
        currentQuestion.visibility = VISIBLE
    }

    fun render(event: AiStreamEvent) {
        when (event) {
            AiStreamEvent.Started -> {
                streaming = true
                renderTranscript()
                answer.clear(); thoughts.clear(); result.text = ""; thinking.text = ""
                status.setText(if (localMode) R.string.ai_local_preparing else R.string.ai_assistant_working)
            }
            AiStreamEvent.LocalGenerating -> status.setText(R.string.ai_generating)
            is AiStreamEvent.Delta -> {
                answer.append(event.text.take((AiLimits.MAX_OUTPUT_CHARS - answer.length).coerceAtLeast(0)))
                thoughts.append(event.thinking.take((AiLimits.MAX_OUTPUT_CHARS - thoughts.length).coerceAtLeast(0)))
                result.text = answer
                thinking.text = thoughts
            }
            is AiStreamEvent.Completed -> {
                streaming = false
                finishTurn()
                renderTranscript(latestInResult = true)
                answer.clear(); answer.append(event.text.take(AiLimits.MAX_OUTPUT_CHARS))
                thoughts.clear(); thoughts.append(event.thinking.take(AiLimits.MAX_OUTPUT_CHARS))
                result.text = answer.toString(); thinking.text = thoughts.toString()
                status.setText(R.string.ai_assistant_finished)
            }
            is AiStreamEvent.Failed -> {
                streaming = false
                renderTranscript()
                clearOutput()
                status.setText(if (event.error is AiProviderError.LocalInputLimit)
                    R.string.ai_assistant_local_input_limit else aiErrorMessage(event.error))
            }
            AiStreamEvent.Cancelled -> {
                streaming = false
                renderTranscript()
                clearOutput()
                status.setText(R.string.ai_assistant_stopped)
            }
        }
        thinking.visibility = if (thinkingVisible && thoughts.isNotEmpty()) VISIBLE else GONE
        history.actions(streaming = streaming)
        updateActions()
    }

    fun renderConversation(value: AiConversation?) {
        history.current(value?.id)
        messages = value?.messages.orEmpty()
        if (streaming && value != null) return
        renderTranscript(latestInResult = true)
        if (value == null) { clearOutput(); status.text = "" }
        else result.text = messages.lastOrNull()?.takeIf { it.role == AiRole.ASSISTANT }?.content.orEmpty()
    }

    private fun renderTranscript(latestInResult: Boolean = false) {
        val split = latestInResult && messages.lastOrNull()?.role == AiRole.ASSISTANT
        transcript.text = (if (split) messages.dropLast(1) else messages).joinToString("\n\n") {
            context.getString(if (it.role == AiRole.USER) R.string.ai_user_message else R.string.ai_assistant_message, it.content)
        }
    }

    private fun finishTurn() {
        currentQuestion.text = ""
        currentQuestion.visibility = GONE
    }

    fun discardConversationHistory() {
        history.current(null)
        messages = emptyList()
        transcript.text = ""
    }

    fun renderModels(models: List<String>, selected: String?) = modelMenu.render(models, selected)

    fun renderLocalModelMode(local: Boolean) {
        if (local != localMode) {
            reasoning = AiReasoningMode.DEFAULT
            reasoningButtonText()
        }
        localMode = local
        prompt.error = null
        reasoningButton.isVisible = !local
        workspace.isVisible = !local
        skills.isVisible = !local
        contextTools.isVisible = contextRows.isVisible && !local
        modelMenu.renderMode(local)
        if (local && action !in dev.zeroinput.ai.api.LocalTextRequest.SUPPORTED_ACTIONS) {
            action = AiAction.ASK
            actionButton.setText(actionLabel(action))
            targetButton.visibility = GONE
        }
    }
    fun compactionState(available: Boolean, undoAvailable: Boolean) {
        compact.isEnabled = available
        undoCompaction.isEnabled = undoAvailable
    }
    fun renderContext(value: AiContextState) {
        contextButton.setText(if (value.latestTurnOmitted) R.string.ai_context_review_latest else R.string.ai_context_title)
        contextRows.render(value)
        workspace.text = context.getString(R.string.ai_workspace_summary,
            value.workspace.persona?.name ?: context.getString(R.string.ai_workspace_default),
            value.workspace.memories.size, value.characterCount, value.characterLimit, value.workspace.skills.size)
    }
    fun renderConversations(values: List<AiConversationSummary>) = history.render(values)
    fun renderSaveState(state: AiConversationSaveState) {
        saveState = state
        newChat.renderNewChatAction(state)
        history.actions(state)
        prompt.isEnabled = state != AiConversationSaveState.WAITING
        updateActions()
    }
    fun renderLoadState(state: AiConversationLoadState) {
        loadState = state
        status.text = when (state) {
            AiConversationLoadState.IDLE -> ""
            AiConversationLoadState.LOADING -> context.getString(R.string.ai_conversations_loading)
            AiConversationLoadState.FAILED -> context.getString(R.string.ai_chat_load_failed)
        }
        updateActions()
    }
    fun renderHistoryStatus(saving: Boolean, loading: Boolean, failed: Boolean) = history.status(saving, loading, failed)

    fun accepted() { prompt.text?.clear() }
    fun queueFull() { prompt.error = context.getString(R.string.ai_queue_full) }
    fun editQueued(action: AiAction, text: String, target: String?) {
        this.action = action
        actionButton.setText(actionLabel(action))
        if (target != null) { targetLanguage = target; targetButton.text = target }
        targetButton.visibility = if (action == AiAction.TRANSLATE) VISIBLE else GONE
        prompt.setText(text)
        prompt.setSelection(prompt.length())
        prompt.requestFocus()
    }
    fun hasDraft() = prompt.text.isNotEmpty()
    fun renderQueue(messages: List<String>, busy: Boolean, paused: Boolean = false) {
        history.actions(queued = busy || messages.isNotEmpty())
        queueBusy = busy
        hasPendingPrompts = messages.isNotEmpty()
        queueRows.removeAllViews()
        if (paused) queueRows.addView(label(14f).apply { setText(R.string.ai_queue_paused) })
        messages.forEachIndexed { index, text ->
            queueRows.addView(label(14f).apply { this.text = context.getString(R.string.ai_queue_item, index + 1, referencePreview(text)) })
            if (paused && !busy) queueRows.addView(button(R.string.ai_queue_retry) { onQueueRetry(index) })
            queueRows.addView(row(button(R.string.ai_queue_edit) { onQueueEdit(index) },
                button(R.string.ai_queue_remove) { onQueueRemove(index) }))
        }
        updateActions()
    }
    fun draftOccupied() { prompt.error = context.getString(R.string.ai_queue_draft_occupied) }

    fun clear() {
        streaming = false
        history.actions(streaming = false)
        history.visibility = GONE
        history.cancelConfirmation()
        history.render(emptyList())
        renderLoadState(AiConversationLoadState.IDLE)
        renderSaveState(AiConversationSaveState.IDLE)
        compactionState(false, false)
        contextTools.visibility = GONE
        renderQueue(emptyList(), false)
        prompt.text?.clear()
        messages = emptyList()
        reasoning = AiReasoningMode.DEFAULT
        reasoningButtonText()
        transcript.text = ""
        clearOutput()
        modelMenu.dismiss()
    }

    private fun clearOutput() {
        finishTurn()
        answer.clear(); thoughts.clear(); result.text = ""; thinking.text = ""; thinking.visibility = GONE
    }
    private fun updateActions() {
        val ready = allowed && prompt.isEnabled && loadState == AiConversationLoadState.IDLE
        send.isEnabled = ready && (saveState != AiConversationSaveState.SAVING || queueBusy)
        send.setText(if (streaming || queueBusy) R.string.ai_queue_send else R.string.ai_submit)
        stop.isEnabled = streaming || queueBusy && hasPendingPrompts
        stop.setText(if (!streaming && queueBusy && hasPendingPrompts) R.string.ai_queue_pause else R.string.ai_cancel)
        interrupt.visibility = if (streaming || queueBusy) VISIBLE else GONE
        interrupt.isEnabled = ready && saveState != AiConversationSaveState.SAVING
        modelMenu.setEnabled(modelChoiceAvailable && !streaming && !queueBusy && saveState == AiConversationSaveState.IDLE)
    }

    private var modelChoiceAvailable = false
    private var localMode = false
    private fun reasoningButtonText() = reasoningButton.setText(when (reasoning) {
        AiReasoningMode.DEFAULT -> R.string.ai_reasoning_default
        AiReasoningMode.FAST -> R.string.ai_reasoning_fast
        AiReasoningMode.DEEP -> R.string.ai_reasoning_deep
    })

    private fun showActions() {
        PopupMenu(context, actionButton).apply {
            val choices = if (localMode) dev.zeroinput.ai.api.LocalTextRequest.SUPPORTED_ACTIONS else AiAction.entries
            choices.forEach { menu.add(0, it.ordinal, it.ordinal, actionLabel(it)).isChecked = it == action }
            setOnMenuItemClickListener {
                AiAction.entries.getOrNull(it.itemId)?.takeIf { value -> value in choices }?.let { selected ->
                    action = selected
                    actionButton.setText(actionLabel(selected))
                    targetButton.visibility = if (selected == AiAction.TRANSLATE) VISIBLE else GONE
                }
                true
            }
            show()
        }
    }

    private fun actionLabel(action: AiAction): Int = when (action) {
        AiAction.ASK -> R.string.ai_action_ask
        AiAction.PLAN -> R.string.ai_action_plan
        AiAction.POLISH -> R.string.ai_action_polish
        AiAction.REWRITE -> R.string.ai_action_rewrite
        AiAction.TRANSLATE -> R.string.ai_action_translate
    }
    private fun row(vararg views: View) = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(LinearLayout(context).apply { orientation = HORIZONTAL; views.forEach { addView(it) } })
    }
    private fun label(size: Float) = TextView(context).apply { textSize = size; isSaveEnabled = false; setPadding(0, dp(6), 0, dp(6)) }
    private fun button(label: Int, action: () -> Unit) = PanelButton(context).apply {
        setText(label); isAllCaps = false; minHeight = dp(48); isSaveEnabled = false; setOnClickListener { if (isEnabled) action() }
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
