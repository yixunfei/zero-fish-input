package dev.zeroinput.ime.ai

import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import com.google.android.material.button.MaterialButton
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ui.limitAiDraft

internal fun hasToolCapacity(selected: Int, additional: Int = 1) =
    selected in 0..AiToolRequest.MAX_TOOLS && additional in 0..(AiToolRequest.MAX_TOOLS - selected)

internal class AiToolTaskView(context: Context) : LinearLayout(context) {
    var onStart: (String) -> Unit = {}
    var onStop: () -> Unit = {}
    var onPick: () -> Unit = {}
    var onClearFiles: () -> Unit = {}
    var onContext: () -> Unit = {}
    var onSkills: () -> Unit = {}
    var onConnections: () -> Unit = {}
    var onVirtualScreen: () -> Unit = {}
    var onSource: (String) -> Unit = {}
    var onNotifications: (Boolean) -> Unit = {}
    var onBackground: (Boolean) -> Unit = {}
    var onSelect: (String, Boolean) -> Unit = { _, _ -> }
    var onApprove: (String, Boolean) -> Unit = { _, _ -> }
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val setup = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll = ScrollView(context).apply { isFillViewport = true }
    private var setupExpanded = true
    private var wasRunning = false
    private val setupToggle = button(R.string.ai_tool_setup_hide) { showSetup(!setupExpanded) }
    private val selectionSummary = TextView(context)
    private val missingTools = TextView(context).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = GONE
    }
    private val tools = LinearLayout(context).apply { orientation = VERTICAL }
    private val toolLimit = TextView(context).apply {
        text = context.getString(R.string.ai_task_tool_limit, AiToolRequest.MAX_TOOLS)
        visibility = GONE
    }
    private val files = TextView(context)
    private val contextLabel = TextView(context)
    private val destination = TextView(context)
    private val status = TextView(context).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val timeline = TextView(context).apply { setTextIsSelectable(true) }
    private val sources = LinearLayout(context).apply { orientation = VERTICAL }
    private val approvalText = TextView(context).apply { setTextIsSelectable(true) }
    private val approvalPreview = ScrollView(context).apply { addView(approvalText); visibility = GONE }
    private val approvalActions = LinearLayout(context)
    private var approval: String? = null
    private val approve = button(R.string.ai_tool_approve) {
        if (approvalPreviewValid) approval?.let { onApprove(it, true) }
    }
    private var approvalPreviewValid = false
    private val prompt = EditText(context).apply {
        id = R.id.ai_tool_prompt; setHint(R.string.ai_tool_prompt)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        isSaveEnabled = false; maxLines = 3; limitAiDraft(AiToolRequest.MAX_INPUT_CHARS)
    }
    private val start = button(R.string.ai_tool_start) { onStart(prompt.text.toString().trim()) }.apply { id = R.id.ai_tool_start }
    private val stop = button(dev.zeroinput.ime.ui.R.string.ai_cancel) { onStop() }
    private val pick = button(R.string.ai_tool_pick) { onPick() }
    private val clearFiles = button(R.string.ai_tool_clear_files) { onClearFiles() }
    private val contextButton = button(R.string.ai_library_title) { onContext() }
    private val skills = button(R.string.ai_skill_title) { onSkills() }
    private val connections = button(R.string.ai_remote_title) { onConnections() }
    private val virtualScreen = button(R.string.ai_virtual_title) { onVirtualScreen() }
    private var updatingModes = false
    private val notificationMode = CheckBox(context).apply {
        setText(R.string.ai_run_notifications); isSaveEnabled = false
        setOnCheckedChangeListener { _, value -> if (!updatingModes) onNotifications(value) }
    }
    private val backgroundMode = CheckBox(context).apply {
        setText(R.string.ai_run_background); isSaveEnabled = false
        setOnCheckedChangeListener { _, value -> if (!updatingModes) onBackground(value) }
    }

    init {
        orientation = VERTICAL; isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        val pad = (16 * resources.displayMetrics.density).toInt(); setPadding(pad, pad, pad, pad)
        addView(scroll.apply { addView(body) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        body.addView(TextView(context).apply { setText(R.string.ai_tool_title); textSize = 24f })
        listOf(destination, selectionSummary, missingTools, status, setupToggle, setup).forEach(body::addView)
        setup.addView(TextView(context).apply { setText(R.string.ai_tool_notice) })
        listOf(pick, clearFiles, files, connections, toolLimit, tools, contextButton, skills, contextLabel,
            virtualScreen, notificationMode, backgroundMode).forEach(setup::addView)
        body.addView(approvalPreview, LayoutParams(LayoutParams.MATCH_PARENT, (160 * resources.displayMetrics.density).toInt()))
        listOf(approvalActions, timeline, sources).forEach(body::addView)
        approvalActions.addView(approve, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        approvalActions.addView(button(R.string.ai_tool_decline) { approval?.let { onApprove(it, false) } }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(prompt)
        addView(LinearLayout(context).apply {
            addView(start, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)); addView(stop, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        })
        approvalActions.visibility = GONE
    }
    fun configure(definitions: List<AiToolDefinition>, selected: Set<String>, labels: List<String>, workspace: AiWorkspaceContext,
        running: Boolean, ready: Boolean, model: String, pickingSource: Boolean = false) {
        tools.removeAllViews()
        val canAdd = hasToolCapacity(selected.size)
        toolLimit.visibility = if (!running && !canAdd) VISIBLE else GONE
        definitions.forEach { definition -> tools.addView(CheckBox(context).apply {
            text = title(definition); isChecked = definition.id in selected
            isEnabled = !running && (isChecked || canAdd); isSaveEnabled = false
            setOnCheckedChangeListener { _, checked -> onSelect(definition.id, checked) }
        }) }
        files.text = if (pickingSource) (labels + context.getString(R.string.ai_task_file_pending)).joinToString("\n")
            else labels.joinToString("\n")
        contextLabel.text = context.getString(R.string.ai_tool_context_count, workspace.persona?.name ?: context.getString(R.string.ai_tool_no_role),
            workspace.memories.size, workspace.skills.size, workspace.characterCount)
        destination.text = context.getString(R.string.ai_tool_destination, model)
        listOf(contextButton, skills, connections, virtualScreen, prompt).forEach { it.isEnabled = !running }
        pick.isEnabled = !running && !pickingSource && labels.size < 8
        clearFiles.isEnabled = !running && (pickingSource || labels.isNotEmpty())
        val byId = definitions.associateBy { it.id }
        val available = selected.intersect(byId.keys)
        val missing = workspace.skills.flatMap { it.missingTools(available) }.distinct()
        renderMissingTools(missing.map { id -> byId[id]?.let(::title) ?: id })
        start.isEnabled = !running && !pickingSource && ready && selected.size in 1..AiToolRequest.MAX_TOOLS &&
            available.size == selected.size && missing.isEmpty()
        stop.isEnabled = running
        selectionSummary.text = context.getString(R.string.ai_tool_selection_summary, selected.size, labels.size, workspace.characterCount)
        if (running && !wasRunning) showSetup(false)
        wasRunning = running
    }
    private fun renderMissingTools(names: List<String>) {
        if (names.isEmpty()) {
            missingTools.visibility = GONE
            missingTools.text = ""
            return
        }
        val message = context.getString(R.string.ai_task_missing_tools, names.joinToString(", "))
        if (missingTools.text == message) return
        missingTools.text = message
        missingTools.visibility = VISIBLE
        missingTools.post {
            if (missingTools.isShown) scroll.scrollTo(0, missingTools.top)
        }
    }
    private fun showSetup(expanded: Boolean) {
        setupExpanded = expanded; setup.visibility = if (expanded) VISIBLE else GONE
        setupToggle.setText(if (expanded) R.string.ai_tool_setup_hide else R.string.ai_tool_setup_show)
    }
    fun event(value: AiToolRunEvent, snapshot: AiTaskSnapshot? = null) {
        approval = value.approval
        approvalActions.visibility = if (value.state == AiToolRunState.APPROVAL) VISIBLE else GONE
        approvalPreview.visibility = approvalActions.visibility
        val preview = if (value.state == AiToolRunState.APPROVAL) approvalDescription(value, snapshot) else null
        approvalPreviewValid = preview != null && approval != null
        approve.isEnabled = approvalPreviewValid
        approvalText.text = preview ?: if (approval != null) context.getString(R.string.ai_tool_target_missing) else ""
        status.setText(when {
            value.networkFailure != null -> dev.zeroinput.ime.ui.aiNetworkErrorMessage(value.networkFailure)
            value.failure == AiToolRunFailure.UNCERTAIN -> R.string.ai_tool_uncertain
            value.failure == AiToolRunFailure.REMOTE_UNCERTAIN -> R.string.ai_tool_remote_uncertain
            value.failure == AiToolRunFailure.CATALOG_CHANGED -> R.string.ai_tool_catalog_changed
            value.failure == AiToolRunFailure.INVALID_CALL -> R.string.ai_tool_invalid_call
            value.failure == AiToolRunFailure.ROUND_LIMIT -> R.string.ai_tool_round_limit
            value.state == AiToolRunState.THINKING -> R.string.ai_tool_thinking
            value.state == AiToolRunState.APPROVAL -> R.string.ai_tool_waiting
            value.state == AiToolRunState.EXECUTING -> R.string.ai_tool_executing
            value.state == AiToolRunState.COMPLETED -> R.string.ai_tool_completed
            value.state == AiToolRunState.STOPPED -> R.string.ai_tool_stopped
            else -> R.string.ai_tool_failed
        })
        if (value.result != null && value.tool != null) {
            append(context.getString(R.string.ai_tool_result, title(value.tool), resultText(value.tool, value.result)))
            if (value.tool.origin == AiToolOrigin.SEARCH) value.result.sources.filter(AiRemotePolicy::source).forEach { url ->
                if (sources.childCount < 25) sources.addView(MaterialButton(context).apply {
                    text = url; maxLines = 2; contentDescription = context.getString(R.string.ai_remote_open_source, url)
                    setOnClickListener { onSource(url) }
                })
            }
        }
        if (value.message.isNotBlank()) append(value.message)
        if (value.state == AiToolRunState.APPROVAL) {
            showSetup(false)
            scroll.post { scroll.scrollTo(0, approvalPreview.top); approvalPreview.scrollTo(0, 0) }
        }
    }
    private fun resultText(tool: AiToolDefinition, result: AiToolResult): String {
        if (tool.origin != AiToolOrigin.FILE || result.status != AiToolResultStatus.FAILED) return result.content
        return when (result.content) {
            AiFileToolExecutor.INVALID_ARGUMENTS -> context.getString(R.string.ai_tool_file_arguments_invalid)
            AiFileToolExecutor.DOCUMENT_ERROR -> context.getString(R.string.ai_tool_file_unavailable)
            else -> result.content
        }
    }

    private fun approvalDescription(event: AiToolRunEvent, snapshot: AiTaskSnapshot?): String? {
        val tool = event.tool ?: return null
        val call = event.call ?: return null
        val args = AiToolJson.objectValue(call.arguments)
        if (tool.origin != AiToolOrigin.FILE || tool.name !in setOf(AiFileTools.READ, AiFileTools.SEARCH)) {
            return context.getString(R.string.ai_tool_approval_preview, title(tool), args.toString(2),
                if (tool.origin == AiToolOrigin.FILE) "" else tool.description)
        }
        val target = snapshot?.labels?.get(args.getString("file")) ?: return null
        return if (tool.name == AiFileTools.READ) {
            context.getString(R.string.ai_tool_read_approval, target, args.getInt("offset"),
                args.getInt("length"), snapshot.model)
        } else {
            val mode = if (args.getBoolean("ignore_case")) R.string.ai_tool_ignore_case else R.string.ai_tool_match_case
            context.getString(R.string.ai_tool_search_approval, target, context.getString(mode), snapshot.model,
                AiFileTools.previewLiteral(args.getString("query")))
        }
    }

    private fun append(text: String) {
        timeline.text = listOf(timeline.text.toString(), text).filter(String::isNotBlank)
            .joinToString("\n\n").takeLastWholeCodePoints(100_000)
    }
    fun clear() { prompt.text?.clear(); clearHistory(); renderMissingTools(emptyList()); showSetup(true); wasRunning = false }
    fun error() { status.setText(R.string.ai_tool_unavailable) }
    fun hasDraft() = prompt.text?.isNotBlank() == true
    fun restoreDraft(text: String) { prompt.setText(text) }
    fun clearHistory() { timeline.text = ""; sources.removeAllViews(); approvalText.text = ""; status.text = ""; approval = null; approvalActions.visibility = GONE; approvalPreview.visibility = GONE }
    fun modes(notifications: Boolean, background: Boolean, editable: Boolean, backgroundPossible: Boolean) {
        updatingModes = true
        notificationMode.isChecked = notifications; notificationMode.isEnabled = editable
        backgroundMode.isChecked = background; backgroundMode.isEnabled = editable && notifications && backgroundPossible
        updatingModes = false
    }
    fun newRun() { clearHistory() }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        prompt.maxLines = if (MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom < 400 * resources.displayMetrics.density) 1 else 3
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
    private fun title(tool: AiToolDefinition) = when (tool.name) {
        AiFileTools.READ -> context.getString(R.string.ai_tool_read)
        AiFileTools.SEARCH -> context.getString(R.string.ai_tool_search_file)
        AiFileTools.SAVE -> context.getString(R.string.ai_tool_save)
        else -> tool.title
    }
    private fun button(label: Int, action: () -> Unit) = MaterialButton(context).apply {
        setText(label); maxLines = 2; minimumHeight = (48 * resources.displayMetrics.density).toInt()
        setOnClickListener { action() }
    }
}
