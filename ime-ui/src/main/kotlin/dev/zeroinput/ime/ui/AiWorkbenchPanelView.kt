package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.Color
import android.content.res.ColorStateList
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.UnderlineSpan
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.ArrayAdapter
import android.widget.HorizontalScrollView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListPopupWindow
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import androidx.core.view.doOnLayout
import com.google.android.material.button.MaterialButton
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ai.api.*

/** Display and explicit user intents only. All draft conversion is owned by the service. */
class AiWorkbenchPanelView(context: Context) : LinearLayout(context) {
    var onSubmit: (AiAction, String, String?) -> Unit = { _, _, _ -> }
    var onCancel: () -> Unit = {}
    var onDeviceAgentDraftChanged: (KeyboardAction) -> Unit = {}
    var onDraftCaretRequested: (KeyboardAction.MoveDraftCaret) -> Unit = {}
    private var draftCaret: DraftCaretUi? = null
    private var draftComposing = false
    private var draftRenderRevision = 0L
    fun renderDraftCaret(value: DraftCaretUi) { draftCaret = value }
    var onDeviceAgentTaskSubmitted: (String) -> Unit = {}
    var onInsert: (String, Boolean, List<Int>?) -> Unit = { _, _, _ -> }
    var onThinkingVisibilityChanged: (Boolean) -> Unit = {}
    var onUseDraftSelection: (String, Int, Int) -> Unit = { _, _, _ -> }
    var onCandidateSelected: (Int, String) -> Unit = { _, _ -> }
    var onCandidatePageChanged: (dev.zeroinput.engine.api.PageDirection) -> Unit = {}
    var onCandidatesExpanded: () -> Unit = {}
    var onReasoningModeChanged: (AiReasoningMode) -> Unit = {}
    var onConversationSelected: (String) -> Boolean = { false }
    var onConversationDeleted: (AiConversationSummary) -> Unit = {}
    var onNewConversation: () -> Unit = {}
    var onConversationsRequested: () -> Unit = {}
    var onConversationRename: (AiConversationSummary) -> Unit = {}
    var onRenameCancelled: () -> Unit = {}
    var onContextAction: (AiContextCommand) -> Unit = {}
    var onPageRequested: () -> Unit = {}
    var onPageSelected: (List<Int>) -> Unit = {}
    var onPageCancelled: () -> Unit = {}
    internal var renaming = false
        private set
    private var detailMode = DetailMode.RESULT
    private enum class DetailMode { RESULT, CONTEXT, CONVERSATIONS, PAGE }
    var onModelSelected: (String) -> Unit = {}
    var onModelModeSelected: (Boolean) -> Unit = {}
    var onLocalModelSettings: () -> Unit = {}
    var onEditingChanged: (Boolean) -> Unit = {}
    var onSettings: () -> Unit = {}
    var onOpenAssistant: () -> Unit = {}
    var onDeviceAgent: () -> Unit = {}
    var onAddContent: () -> Unit = {}
    var onImportContent: () -> Unit = {}
    var onRemoveAttachment: (Int) -> Unit = {}
    private var action = AiAction.ASK
    private var languageIndex = 0
    private var streaming = false
    private var preparingLocal = false
    private var completedResult = false
    private var hasDisplayedResult = false
    private var transcriptExpanded = false
    private var showingSections = false
    private var hasTranscript = false
    private var hasCandidates = false
    private var committedDraftLength = 0
    private var showThinking = true
    private val thinkingTextValue = StringBuilder()
    private var reasoningMode = AiReasoningMode.DEFAULT
    private var inputLanguage = InputLanguage.CHINESE
    private var deviceAgentMode = false
    var editing = false
        private set
    val isDeviceAgentMode: Boolean get() = deviceAgentMode
    val editingHeightDp: Int get() = 216 + (if (showAttachments) 48 else 0) +
        (if (hasCandidates) 48 else 0)

    internal var workPanelDensity = WorkPanelDensity.STANDARD
    private var inputHost: WorkPanelInputView? = null
    internal val keyboardControlsHeightDp: Int get() =
        if (deviceAgentMode) 48 else 144 + if (showAttachments) 48 else 0

    private val inputStatus = textView().apply {
        textSize = 12f
        setPadding(dp(12), dp(3), dp(12), 0)
        setTextColor(resolveColor(com.google.android.material.R.attr.colorPrimary, currentTextColor))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    private val model: MaterialButton = button(R.string.ai_switch_model) { modelMenu.show() }.apply {
        id = R.id.ai_model_button
    }
    private val modelMenu: AiModelMenu = AiModelMenu(model, { onModelSelected(it); setEditing(true) }, { onSettings() },
        { onModelModeSelected(it); setEditing(true) }, { onLocalModelSettings() })
    private var saveState = AiConversationSaveState.IDLE
    private val savingAnswer get() = saveState == AiConversationSaveState.SAVING ||
        saveState == AiConversationSaveState.WAITING
    private var loadState = AiConversationLoadState.IDLE
    private val newConversation = button(R.string.ai_new_conversation) {
        onNewConversation()
        if (saveState != AiConversationSaveState.WAITING) setEditing(true)
    }

    private val draft = DraftTextView(context).apply {
        styleWorkPanelInput()
        setPadding(dp(12), dp(4), dp(12), dp(4))
        onCaretRequested = { if (!streaming && !renaming) onDraftCaretRequested(it) }
        id = R.id.ai_draft_text
        maxLines = Int.MAX_VALUE
        minHeight = dp(48)
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.ai_edit)
        setOnClickListener { setEditing(true) }
    }
    private val draftViewport = ScrollView(context).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = true
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(draft, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val editingBackground = workPanelFieldBackground(true)
    private val readingBackground = workPanelFieldBackground(false)
    private val draftBox = object : LinearLayout(context) {
        init {
            orientation = VERTICAL
            addView(inputStatus, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(draftViewport, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            // A candidate row can shrink this box. Always leave a full line for the draft.
            val showStatus = inputHost == null || workPanelDensity == WorkPanelDensity.STANDARD ||
                streaming || renaming || deviceAgentMode
            inputStatus.isVisible = showStatus && MeasureSpec.getSize(heightMeasureSpec) >=
                dp(48) + inputStatus.lineHeight + inputStatus.paddingTop
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }
    private val candidates = AiCandidateSuggestionsView(context).apply {
        onCandidateSelected = { index, id -> this@AiWorkbenchPanelView.onCandidateSelected(index, id) }
        onPageChanged = { this@AiWorkbenchPanelView.onCandidatePageChanged(it) }
        onExpandRequested = { this@AiWorkbenchPanelView.onCandidatesExpanded() }
    }
    private val transcript = textView()
    private val result = textView().apply {
        id = R.id.ai_result_text
        // Android's native selection action mode provides whole or partial copy
        // without the IME reading or writing the system clipboard itself.
        setTextIsSelectable(true)
    }
    private val thinkingText = textView().apply { id = R.id.ai_thinking_text; visibility = GONE }
    private val resultSections = AiResultSelectionView(context).apply {
        id = R.id.ai_result_sections
        onSelectionChanged = { refreshInsertEnabled() }
    }
    private val conversationRows = AiConversationListView(context).apply {
        onSelect = { if (onConversationSelected(it)) showDetail(DetailMode.RESULT) }
        onDelete = { onConversationDeleted(it) }
        onRename = { onConversationRename(it) }
        onRefresh = { onConversationsRequested() }
    }
    private val contextRows = AiContextView(context).apply {
        onHistory = { revision, index, included -> onContextAction(AiContextCommand.History(revision, index, included)) }
        onRecent = { onContextAction(AiContextCommand.Recent(it)) }
        onClear = { onContextAction(AiContextCommand.Clear(it)) }
        onRemove = { revision, index -> onContextAction(AiContextCommand.Remove(revision, index)) }
    }
    private val pageRows = AiPageSelectionView(context).apply {
        onSelectionChanged = { selected -> if (detailMode == DetailMode.PAGE) submit.isEnabled = selected }
    }
    private val answerButton = button(R.string.ai_show_result) { showDetail(DetailMode.RESULT) }
    private val transcriptToggle = button(R.string.ai_show_history) {
        transcriptExpanded = !transcriptExpanded
        updateTranscriptVisibility()
    }
    private val contextButton = button(R.string.ai_context_title) { showDetail(DetailMode.CONTEXT) }
    private val pageButton = button(R.string.ai_page_reference) { onPageRequested() }
    private val conversationsButton = button(R.string.ai_conversations_title) {
        showDetail(DetailMode.CONVERSATIONS); onConversationsRequested()
    }
    private val renameCancel = button(R.string.ai_rename_cancel) { onRenameCancelled() }.apply { visibility = GONE }
    private val detailContent = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(conversationRows)
        addView(contextRows)
        addView(pageRows)
        addView(transcriptToggle)
        addView(transcript)
        addView(result)
        addView(thinkingText)
        addView(resultSections)
    }
    private val detail = ScrollView(context).apply {
        id = R.id.ai_result_viewport
        addView(detailContent)
        isFillViewport = true
        isVerticalScrollBarEnabled = true
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
    }
    private val target = button(R.string.ai_target_language_hint) { cycleLanguage() }
    private val reasoning = button(R.string.ai_reasoning_default) { cycleReasoningMode() }
    private val edit = button(R.string.ai_edit) {
        if (detailMode == DetailMode.PAGE) { onPageCancelled(); clearPage() }
        else setEditing(!editing)
    }
    private val submit = button(R.string.ai_submit, primary = true) { submit() }
    private val deviceCancel = button(R.string.ai_device_agent_cancel) { onCancel() }
    // Task output never enters the selectable chat result, history or insertion controls.
    private val deviceResult = textView().apply {
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO
        if (android.os.Build.VERSION.SDK_INT >= 29) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO
    }
    private val deviceResultViewport = ScrollView(context).apply {
        visibility = GONE
        isSaveEnabled = false
        addView(deviceResult)
    }
    private var selectionMode: ActionMode? = null
    private val cancel = button(R.string.ai_cancel) { onCancel() }
    private val insert = button(R.string.ai_insert_all, primary = true) {
        if (completedResult) onInsert(result.text.toString(), false,
            if (showingSections) resultSections.selection else null)
    }.apply {
        id = R.id.ai_insert_result
        maxLines = 2
        ellipsize = null
        setPadding(dp(4), 0, dp(4), 0)
        insetTop = 0
        insetBottom = 0
        backgroundTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(resolveColor(com.google.android.material.R.attr.colorPrimary, Color.BLACK), Color.TRANSPARENT),
        )
    }
    private val sectionMode = button(R.string.ai_select_result_sections) {
        if (completedResult && !deviceAgentMode && detailMode != DetailMode.PAGE) {
            showDetail(DetailMode.RESULT)
            showingSections = !showingSections
            if (showingSections) resultSections.prepare(result.text)
            detail.scrollTo(0, 0)
            updateResultPresentation()
            refreshCommands()
        }
    }.apply { id = R.id.ai_result_sections_toggle }
    private val thinking = com.google.android.material.switchmaterial.SwitchMaterial(context).apply {
        id = R.id.ai_thinking_toggle
        setText(R.string.ai_show_thinking_short)
        // The IME theme does not supply SwitchCompat's optional on/off labels.
        showText = false
        setUseMaterialThemeColors(true)
        contentDescription = context.getString(R.string.ai_show_thinking)
        textSize = 12f
        minWidth = 0
        minimumWidth = 0
        setPadding(0, 0, 0, 0)
        isChecked = true
        setOnCheckedChangeListener { _, checked ->
            showThinking = checked
            updateResultPresentation()
            onThinkingVisibilityChanged(checked)
        }
    }
    private val settings = button(R.string.ai_settings) { onSettings() }
    private val assistant = button(R.string.ai_assistant_fullscreen) { onOpenAssistant() }
    private val deviceAgent = button(R.string.ai_device_agent_open_task) {
        if (!modelMenu.local && !deviceAgentMode && !savingAnswer) onDeviceAgent()
    }
    private val addContent = button(R.string.ai_add_content) { onAddContent() }
    private val importContent = button(R.string.ai_import_content) { onImportContent() }
    private val more = panelIconButton(context, R.drawable.ic_keyboard_tools, R.string.ai_more) { showMore() }
    private var moreMenu: ListPopupWindow? = null
    private val attachmentRow = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val showAttachments get() = !deviceAgentMode && !modelMenu.local && attachmentRow.isNotEmpty()
    private val actions = AiAction.entries.associateWith { value ->
        button(actionLabel(value)) {
            action = value
            updateActionStyles()
            if (value == AiAction.TRANSLATE) target.doOnLayout {
                if (it.isShown) it.requestRectangleOnScreen(android.graphics.Rect(0, 0, it.width, it.height), true)
            }
        }
    }
    private lateinit var headerRow: LinearLayout
    private lateinit var controlsRow: View
    private lateinit var attachmentViewport: HorizontalScrollView
    private val controls = LinearLayout(context).apply { orientation = VERTICAL }
    private val controlsViewport = ScrollView(context).apply {
        isSaveEnabled = false
        addView(controls)
    }

    init {
        orientation = VERTICAL
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        isSaveEnabled = false
        setPadding(dp(8), 0, dp(8), 0)
        headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            addView(model, LayoutParams(0, dp(48), 1f))
            addView(newConversation, LayoutParams(dp((88 * resources.configuration.fontScale.coerceAtLeast(1f)).toInt()), dp(48)))
            addView(thinking, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        }
        controls.addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        controlsRow = scrollRow(listOf(renameCancel, sectionMode, contextButton) + actions.values + listOf(target,
            conversationsButton, answerButton, pageButton, reasoning, deviceAgent))
        controls.addView(controlsRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        controls.addView(draftBox, LayoutParams(LayoutParams.MATCH_PARENT, dp(72)))
        controls.addView(candidates, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        attachmentViewport = HorizontalScrollView(context).apply { addView(attachmentRow) }
        controls.addView(attachmentViewport)
        addView(controlsViewport, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(detail, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(deviceResultViewport, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            isBaselineAligned = false
            listOf(submit, deviceCancel, edit, insert).forEach {
                addView(it, LayoutParams(0, dp(48), if (it === insert) 1.5f else 1f).apply { marginEnd = dp(2) })
            }
            addView(more, LayoutParams(dp(48), dp(48)))
        }, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        cancel.visibility = GONE
        detailContent.addView(cancel, 0)
        importContent.visibility = GONE
        configureDraftSelection()
        updateDeviceAgentVisibility()
        renderConversations(emptyList())
        updateActionStyles()
        render(AiStreamEvent.Cancelled)
        updateDetailVisibility()
    }

    fun renderDraft(value: String, language: InputLanguage = inputLanguage, preedit: String = "") {
        draft.error = null
        committedDraftLength = value.length
        draftComposing = preedit.isNotEmpty()
        val insertion = draftCaret?.offset?.coerceIn(0, value.length) ?: value.length
        // Unconverted code stays visually distinct: without the underline a
        // half-typed pinyin reading looks like committed draft text.
        if (preedit.isEmpty()) {
            draft.text = value
        } else {
            val composing = SpannableStringBuilder(value).insert(insertion, preedit)
            composing.setSpan(UnderlineSpan(), insertion, insertion + preedit.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            draft.setText(composing, TextView.BufferType.SPANNABLE)
        }
        draft.renderCaret(draftCaret, preedit.length)
        val revision = ++draftRenderRevision
        draftViewport.post {
            if (draftRenderRevision == revision) draft.bringPointIntoView(insertion + preedit.length)
        }
        inputLanguage = language
        renderInputStatus()
        refreshCommands()
    }

    fun setDeviceAgentMode(value: Boolean) {
        if (deviceAgentMode == value) return
        clearDeviceResult()
        selectionMode?.finish()
        selectionMode = null
        deviceAgentMode = value
        if (value) {
            showDetail(DetailMode.RESULT)
            cancel.setText(R.string.ai_device_agent_cancel)
            cancel.visibility = VISIBLE
            cancel.isEnabled = true
            deviceCancel.visibility = VISIBLE
            setEditing(true)
        } else {
            cancel.setText(R.string.ai_cancel)
            cancel.visibility = GONE
            cancel.isEnabled = false
            deviceCancel.visibility = GONE
            setEditing(false)
        }
        updateDeviceAgentVisibility()
        refreshCommands()
        renderInputStatus()
    }

    internal fun showDeviceResult(message: String) {
        if (!deviceAgentMode) return
        renderDraft("")
        deviceResult.text = message
        deviceResultViewport.scrollTo(0, 0)
        deviceResultViewport.visibility = VISIBLE
        controlsViewport.visibility = GONE
        submit.visibility = GONE
        deviceCancel.setText(R.string.key_done)
        setEditing(false)
    }

    private fun clearDeviceResult() {
        deviceResult.text = ""
        deviceResultViewport.visibility = GONE
        controlsViewport.visibility = VISIBLE
        submit.visibility = VISIBLE
        deviceCancel.setText(R.string.ai_device_agent_cancel)
    }

    fun renderCandidates(value: dev.zeroinput.engine.api.EngineSnapshot) {
        candidates.render(value)
        hasCandidates = value.candidates.isNotEmpty()
        candidates.visibility = if (editing && hasCandidates) VISIBLE else GONE
    }

    fun setCandidatesExpanded(value: Boolean) = candidates.setExpanded(value)

    // The draft row can be hosted outside this panel in a compact window.
    internal fun cancelCandidateGestures() = candidates.cancelPendingInputEvents()

    internal fun setKeyboardInputHost(host: WorkPanelInputView?) {
        val previous = inputHost
        if (previous === host) return
        inputHost = host
        if (previous == null) {
            controls.removeView(draftBox)
            controls.removeView(candidates)
        } else {
            previous.draft.removeView(draftBox)
            previous.candidates.removeView(candidates)
        }
        if (host == null) {
            val index = controls.indexOfChild(attachmentViewport)
            controls.addView(draftBox, index, LayoutParams(LayoutParams.MATCH_PARENT, dp(72)))
            controls.addView(candidates, index + 1, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
            controlsViewport.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        } else {
            host.draft.addView(draftBox, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            host.candidates.addView(candidates, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
            // Keep the main actions visible while supplementary controls can scroll.
            controlsViewport.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
            draftBox.visibility = VISIBLE
        }
        draft.renderCaret(draftCaret, (draft.length() - committedDraftLength).coerceAtLeast(0))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (inputHost != null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        // Short landscape panels must leave a scrollable reading area below the controls.
        val compactReading = !editing && (detailMode != DetailMode.RESULT ||
            MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED && MeasureSpec.getSize(heightMeasureSpec) < dp(320))
        val compactEditing = editing && MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            MeasureSpec.getSize(heightMeasureSpec) < dp(editingHeightDp)
        draftBox.visibility = if (compactReading) GONE else VISIBLE
        draftBox.layoutParams.height = if (compactEditing) dp(48) else dp(72)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun renderImportedContent(available: Boolean, names: List<String>) {
        if (available != importContent.isVisible) dismissMoreMenu()
        importContent.visibility = if (available) VISIBLE else GONE
        attachmentRow.removeAllViews()
        names.forEachIndexed { index, name ->
            attachmentRow.addView(buttonText(context.getString(R.string.ai_remove_attachment, name)) {
                onRemoveAttachment(index)
            })
        }
        attachmentViewport.isVisible = showAttachments
    }

    fun setEditing(value: Boolean) {
        if (value && deviceResultViewport.isVisible) return
        if (value) conversationRows.cancelConfirmation()
        if (editing == value) return
        if (value && detailMode == DetailMode.PAGE) {
            onPageCancelled()
            pageRows.render(null)
            detailMode = DetailMode.RESULT
            updateDetailVisibility()
        }
        editing = value
        candidates.visibility = if (value && hasCandidates) VISIBLE else GONE
        detail.visibility = if (value || deviceAgentMode) GONE else VISIBLE
        refreshCommands()
        renderInputStatus()
        onEditingChanged(value)
    }

    fun renderConversations(values: List<AiConversationSummary>) { conversationRows.render(values) }

    fun renderSaveState(state: AiConversationSaveState) {
        saveState = state
        modelMenu.setEnabled(state == AiConversationSaveState.IDLE)
        conversationRows.actions(state)
        newConversation.renderNewChatAction(state, compact = true)
        refreshCommands()
    }

    fun renderLoadState(state: AiConversationLoadState) {
        loadState = state
        if (state != AiConversationLoadState.IDLE) {
            result.setText(if (state == AiConversationLoadState.LOADING) R.string.ai_conversations_loading
                else R.string.ai_chat_load_failed)
            hasDisplayedResult = true
            updateResultPresentation()
        }
        refreshCommands()
    }

    fun renderHistoryStatus(saving: Boolean, loading: Boolean, failed: Boolean) {
        conversationRows.status(saving, loading, failed)
    }

    fun renderContext(value: AiContextState) {
        contextRows.render(value)
        contextButton.text = if (value.latestTurnOmitted) context.getString(R.string.ai_context_review_latest)
        else context.getString(R.string.ai_context_short_count,
            value.references.size + value.selectedHistory.size)
    }

    fun renderPage(texts: List<String>?, incomplete: Boolean, loading: Boolean) {
        if (deviceAgentMode) return
        pageRows.render(texts, incomplete, loading)
        showDetail(DetailMode.PAGE)
    }

    fun clearPage() {
        pageRows.render(null)
        if (detailMode == DetailMode.PAGE) showDetail(DetailMode.CONTEXT)
    }

    fun renderRenaming(value: Boolean) {
        renaming = value
        updateDraftHint()
        refreshCommands()
        renameCancel.isVisible = value && !deviceAgentMode
        pageButton.isEnabled = !value
        contextButton.isEnabled = !value
        conversationsButton.isEnabled = !value
        actions.values.forEach { it.isEnabled = !value }
        target.isEnabled = !value
        renderInputStatus()
        if (value) setEditing(true)
    }

    private fun showDetail(mode: DetailMode) {
        if (detailMode == DetailMode.CONTEXT && mode != DetailMode.CONTEXT) contextRows.closePreview()
        if (detailMode == DetailMode.PAGE && mode != DetailMode.PAGE) {
            onPageCancelled()
            pageRows.render(null)
        }
        detailMode = mode
        setEditing(false)
        updateDetailVisibility()
    }

    private fun updateDetailVisibility() {
        if (detailMode != DetailMode.CONVERSATIONS) conversationRows.cancelConfirmation()
        conversationRows.visibility = if (detailMode == DetailMode.CONVERSATIONS) VISIBLE else GONE
        contextRows.visibility = if (detailMode == DetailMode.CONTEXT) VISIBLE else GONE
        pageRows.visibility = if (detailMode == DetailMode.PAGE) VISIBLE else GONE
        // Previous turns are reviewed explicitly through the collapsed context entry.
        transcript.visibility = GONE
        updateTranscriptVisibility()
        updateResultPresentation()
        refreshCommands()
        requestLayout()
    }

    fun renderConversation(value: AiConversation?) {
        conversationRows.current(value?.id)
        val messages = value?.messages.orEmpty()
        val latest = messages.lastOrNull()?.takeIf { it.role == AiRole.ASSISTANT }
        result.text = latest?.content.orEmpty()
        showingSections = false
        thinkingTextValue.setLength(0)
        thinkingText.text = ""
        completedResult = false
        hasDisplayedResult = latest != null
        resultSections.clear()
        insert.isEnabled = false
        val history = if (latest == null) messages else messages.dropLast(1)
        transcript.text = history.joinToString("\n\n") { message ->
            context.getString(if (message.role == AiRole.USER) R.string.ai_user_message else R.string.ai_assistant_message,
                message.content)
        }
        hasTranscript = history.isNotEmpty()
        transcriptExpanded = false
        updateTranscriptVisibility()
        updateResultPresentation()
    }

    fun discardConversationHistory() {
        conversationRows.current(null)
        transcript.text = ""
        hasTranscript = false
        transcriptExpanded = false
        updateTranscriptVisibility()
    }

    fun renderModels(models: List<String>, selected: String?) { modelMenu.render(models, selected) }

    fun renderLocalModelMode(local: Boolean) {
        if (modelMenu.local != local) {
            dismissMoreMenu()
            reasoningMode = AiReasoningMode.DEFAULT
            reasoning.setText(R.string.ai_reasoning_default)
        }
        modelMenu.renderMode(local)
        updateModelControls()
    }

    private fun updateModelControls() {
        val local = modelMenu.local
        attachmentViewport.isVisible = showAttachments
        pageButton.isVisible = !deviceAgentMode && !local
        reasoning.isVisible = !deviceAgentMode && !local
        deviceAgent.isVisible = !deviceAgentMode && !local
        val supported = dev.zeroinput.ai.api.LocalTextRequest.SUPPORTED_ACTIONS
        actions.forEach { (value, button) -> button.isVisible = !deviceAgentMode && (!local || value in supported) }
        if (local && action !in supported) {
            action = AiAction.ASK
            updateActionStyles()
        }
    }

    fun render(event: AiStreamEvent) {
        when (event) {
            AiStreamEvent.Started -> {
                streaming = true
                preparingLocal = modelMenu.local
                completedResult = false
                hasDisplayedResult = false
                showingSections = false
                result.text = ""
                thinkingTextValue.setLength(0)
                thinkingText.text = ""
                resultSections.clear()
                showDetail(DetailMode.RESULT)
                detail.scrollTo(0, 0)
                cancel.isEnabled = true
                cancel.visibility = VISIBLE
                renderInputStatus()
                insert.isEnabled = false
            }
            AiStreamEvent.LocalGenerating -> {
                preparingLocal = false
                renderInputStatus()
            }
            is AiStreamEvent.Delta -> {
                if (event.text.isNotEmpty()) result.append(event.text)
                if (event.thinking.isNotEmpty()) {
                    thinkingTextValue.append(event.thinking)
                    thinkingText.text = context.getString(R.string.ai_thinking_content, thinkingTextValue.toString())
                }
                hasDisplayedResult = result.text.isNotBlank() || thinkingTextValue.isNotBlank()
            }
            is AiStreamEvent.Completed -> {
                streaming = false
                result.text = event.text
                thinkingTextValue.setLength(0)
                thinkingTextValue.append(event.thinking)
                thinkingText.text = if (event.thinking.isBlank()) "" else
                    context.getString(R.string.ai_thinking_content, event.thinking)
                completedResult = event.text.isNotBlank()
                hasDisplayedResult = event.text.isNotBlank()
                showingSections = false
                resultSections.clear()
                detail.scrollTo(0, 0)
                cancel.isEnabled = false
                cancel.visibility = GONE
                renderInputStatus()
                insert.isEnabled = event.text.isNotBlank()
            }
            is AiStreamEvent.Failed -> {
                streaming = false
                completedResult = false
                hasDisplayedResult = true
                showingSections = false
                resultSections.clear()
                showDetail(DetailMode.RESULT)
                result.setText(aiErrorMessage(event.error))
                thinkingTextValue.setLength(0)
                thinkingText.text = ""
                cancel.isEnabled = false
                cancel.visibility = GONE
                renderInputStatus()
                insert.isEnabled = false
            }
            AiStreamEvent.Cancelled -> {
                streaming = false
                completedResult = false
                hasDisplayedResult = false
                showingSections = false
                resultSections.clear()
                result.text = ""
                thinkingTextValue.setLength(0)
                thinkingText.text = ""
                cancel.isEnabled = false
                cancel.visibility = GONE
                renderInputStatus()
                insert.isEnabled = false
            }
        }
        conversationRows.actions(streaming = streaming)
        updateResultPresentation()
        refreshCommands()
    }

    private fun renderInputStatus() {
        if (renaming) inputStatus.setText(R.string.ai_conversation_rename)
        else if (streaming) inputStatus.setText(if (preparingLocal) R.string.ai_local_preparing else R.string.ai_generating)
        else if (deviceAgentMode) inputStatus.setText(R.string.ai_device_agent_running)
        else inputStatus.text = context.getString(if (editing) R.string.ai_draft_mode else R.string.ai_result_mode,
            context.getString(if (inputLanguage == InputLanguage.CHINESE) R.string.ai_input_chinese else R.string.ai_input_english))
        draft.isSelected = editing
        draftBox.background = if (editing) editingBackground else readingBackground
    }

    private fun showMore() {
        if (dismissMoreMenu() || !more.isShown || more.windowToken == null) return
        val commands = if (modelMenu.local) listOf(assistant, settings)
        else listOf(assistant, importContent, addContent, settings).filter { it !== importContent || importContent.isVisible }
        // A focusable popup can take focus from the host editor and end the IME session on dismissal.
        val menu = ListPopupWindow(context).apply {
            anchorView = more
            isModal = false
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setDropDownGravity(Gravity.END)
            width = minOf(dp(260), rootView.width)
            setAdapter(ArrayAdapter(context, android.R.layout.simple_list_item_1, commands.map { it.text }))
        }
        menu.setOnDismissListener { if (moreMenu === menu) moreMenu = null }
        menu.setOnItemClickListener { _, _, index, _ ->
            if (moreMenu === menu && menu.isShowing && more.isShown) {
                dismissMoreMenu()
                commands[index].performClick()
            }
        }
        moreMenu = menu
        menu.show()
    }

    internal fun dismissMoreMenu(): Boolean {
        val menu = moreMenu ?: return false
        moreMenu = null
        menu.dismiss()
        return true
    }

    fun reset() {
        clearDeviceResult()
        selectionMode?.finish()
        selectionMode = null
        dismissMoreMenu()
        renderLoadState(AiConversationLoadState.IDLE)
        renderSaveState(AiConversationSaveState.IDLE)
        contextRows.closePreview()
        renderRenaming(false)
        detailMode = DetailMode.RESULT
        updateDetailVisibility()
        contextRows.render(AiContextState())
        pageRows.render(null)
        conversationRows.status(false, false, false)
        modelMenu.render(emptyList(), null)
        renderImportedContent(false, emptyList())
        draft.text = ""
        draftCaret = null
        draftRenderRevision++
        draftComposing = false
        draft.renderCaret(null)
        hasCandidates = false
        candidates.clear()
        transcript.text = ""
        hasTranscript = false
        transcriptExpanded = false
        hasDisplayedResult = false
        thinkingTextValue.setLength(0)
        thinkingText.text = ""
        languageIndex = 0
        reasoningMode = AiReasoningMode.DEFAULT
        reasoning.setText(R.string.ai_reasoning_default)
        action = AiAction.ASK
        deviceAgentMode = false
        cancel.setText(R.string.ai_cancel)
        cancel.visibility = GONE
        cancel.isEnabled = false
        deviceCancel.visibility = GONE
        updateDeviceAgentVisibility()
        updateActionStyles()
        renderConversations(emptyList())
        render(AiStreamEvent.Cancelled)
        setEditing(false)
    }

    override fun onDetachedFromWindow() {
        dismissMoreMenu()
        modelMenu.dismiss()
        super.onDetachedFromWindow()
    }

    private fun refreshCommands() {
        val selecting = detailMode == DetailMode.PAGE
        submit.setText(when {
            selecting -> R.string.ai_page_add
            deviceAgentMode -> R.string.ai_device_agent_start
            renaming -> R.string.ai_rename_save
            else -> R.string.ai_submit
        })
        edit.setText(when {
            selecting -> R.string.ai_page_cancel
            deviceAgentMode -> R.string.ai_device_agent_cancel
            editing -> R.string.ai_read
            else -> R.string.ai_edit
        })
        edit.isEnabled = !deviceAgentMode
        insert.visibility = if (selecting || deviceAgentMode) GONE else VISIBLE
        sectionMode.visibility = if (selecting || deviceAgentMode || !completedResult) GONE else VISIBLE
        sectionMode.isEnabled = completedResult && !streaming
        sectionMode.setText(if (showingSections) R.string.ai_show_result else R.string.ai_select_result_sections)
        insert.setText(if (showingSections) R.string.ai_insert_selected else R.string.ai_insert_all)
        deviceCancel.visibility = if (deviceAgentMode) VISIBLE else GONE
        deviceAgent.isEnabled = !savingAnswer
        submit.isEnabled = if (selecting) pageRows.selection.isNotEmpty() else
            !streaming && draft.text.isNotBlank() && (deviceAgentMode || renaming ||
                loadState == AiConversationLoadState.IDLE && !savingAnswer)
        refreshInsertEnabled()
    }

    private fun updateDeviceAgentVisibility() {
        val ordinary = !deviceAgentMode
        headerRow.visibility = if (ordinary) VISIBLE else GONE
        controlsRow.visibility = if (ordinary) VISIBLE else GONE
        detail.visibility = if (ordinary && !editing) VISIBLE else GONE
        renameCancel.isVisible = ordinary && renaming
        target.isVisible = ordinary && action == AiAction.TRANSLATE
        listOf(contextButton, conversationsButton, answerButton, edit, sectionMode, insert, more).forEach {
            it.visibility = if (ordinary) VISIBLE else GONE
        }
        updateModelControls()
        deviceCancel.visibility = if (deviceAgentMode) VISIBLE else GONE
        updateDraftHint()
    }

    private fun refreshInsertEnabled() {
        insert.isEnabled = completedResult && !renaming && !streaming && (!showingSections || resultSections.selection.isNotEmpty())
    }

    private fun updateResultPresentation() {
        val showingResult = detailMode == DetailMode.RESULT
        result.visibility = if (showingResult && hasDisplayedResult && !showingSections) VISIBLE else GONE
        resultSections.visibility = if (showingResult && completedResult && showingSections) VISIBLE else GONE
        thinking.visibility = if (showingResult && !showingSections) VISIBLE else GONE
        thinkingText.visibility = if (showingResult && !showingSections && showThinking && thinkingTextValue.isNotBlank()) VISIBLE else GONE
    }

    fun setThinkingVisible(value: Boolean) {
        if (thinking.isChecked != value) {
            thinking.isChecked = value
        } else if (showThinking != value) {
            showThinking = value
            updateResultPresentation()
        }
    }

    private fun updateTranscriptVisibility() {
        transcriptToggle.visibility = if (detailMode == DetailMode.RESULT && hasTranscript) VISIBLE else GONE
        transcript.visibility = if (detailMode == DetailMode.RESULT && hasTranscript && transcriptExpanded) VISIBLE else GONE
        transcriptToggle.setText(if (transcriptExpanded) R.string.ai_hide_history else R.string.ai_show_history)
    }

    private fun configureDraftSelection() {
        draft.setTextIsSelectable(true)
        draft.customSelectionActionModeCallback = object : ActionMode.Callback {
            private fun populate(menu: Menu) {
                menu.clear()
                if (deviceAgentMode) return
                menu.add(Menu.NONE, SELECTION_ACTION_ID, Menu.NONE, R.string.ai_use_selection).apply {
                    isEnabled = !streaming && !renaming && !draftComposing
                    setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }
            }
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                populate(menu)
                if (deviceAgentMode) return false
                selectionMode = mode
                return true
            }
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean { populate(menu); return true }
            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                if (mode !== selectionMode || deviceAgentMode || item.itemId != SELECTION_ACTION_ID ||
                    streaming || renaming || draftComposing) return false
                val start = minOf(draft.selectionStart, draft.selectionEnd)
                val end = maxOf(draft.selectionStart, draft.selectionEnd)
                if (start < 0 || end <= start || end > committedDraftLength) return false
                val source = draft.text.subSequence(0, committedDraftLength).toString()
                mode.finish()
                if (source.substring(start, end).isNotBlank()) onUseDraftSelection(source, start, end)
                return true
            }
            override fun onDestroyActionMode(mode: ActionMode) {
                if (selectionMode === mode) selectionMode = null
            }
        }
    }

    private fun submit() {
        if (detailMode == DetailMode.PAGE) { onPageSelected(pageRows.selection); return }
        if (streaming) return
        val text = draft.text.toString().trim()
        if (text.isBlank()) { draft.error = context.getString(R.string.ai_input_required); return }
        draft.error = null
        if (deviceAgentMode) {
            onDeviceAgentTaskSubmitted(text)
            return
        }
        val language = resources.getStringArray(R.array.ai_target_languages)[languageIndex]
        onSubmit(action, text, language)
    }

    private fun cycleLanguage() {
        val languages = resources.getStringArray(R.array.ai_target_languages)
        languageIndex = (languageIndex + 1) % languages.size
        updateActionStyles()
    }

    private fun cycleReasoningMode() {
        if (modelMenu.local || deviceAgentMode) return
        reasoningMode = when (reasoningMode) {
            AiReasoningMode.DEFAULT -> AiReasoningMode.FAST
            AiReasoningMode.FAST -> AiReasoningMode.DEEP
            AiReasoningMode.DEEP -> AiReasoningMode.DEFAULT
        }
        reasoning.setText(when (reasoningMode) {
            AiReasoningMode.DEFAULT -> R.string.ai_reasoning_default
            AiReasoningMode.FAST -> R.string.ai_reasoning_fast
            AiReasoningMode.DEEP -> R.string.ai_reasoning_deep
        })
        onReasoningModeChanged(reasoningMode)
    }

    private fun updateActionStyles() {
        updateDraftHint()
        actions.forEach { (value, view) ->
            view.isSelected = value == action
            view.isCheckable = true
            view.isChecked = value == action
            val selected = value == action
            view.backgroundTintList = ColorStateList.valueOf(resolveColor(
                if (selected) com.google.android.material.R.attr.colorPrimaryContainer
                else com.google.android.material.R.attr.colorSurface, Color.TRANSPARENT))
            view.setTextColor(resolveColor(if (selected) com.google.android.material.R.attr.colorOnPrimaryContainer
                else com.google.android.material.R.attr.colorOnSurface, Color.BLACK))
        }
        target.isVisible = !deviceAgentMode && action == AiAction.TRANSLATE
        target.text = resources.getStringArray(R.array.ai_target_languages)[languageIndex]
    }

    private fun updateDraftHint() {
        draft.setHint(when {
            deviceAgentMode -> R.string.ai_device_agent_target_hint
            renaming -> R.string.ai_rename_hint
            else -> when (action) {
                AiAction.ASK -> R.string.ai_input_hint
                AiAction.PLAN -> R.string.ai_plan_hint
                AiAction.POLISH -> R.string.ai_polish_hint
                AiAction.REWRITE -> R.string.ai_rewrite_hint
                AiAction.TRANSLATE -> R.string.ai_translate_hint
            }
        })
    }

    private fun scrollRow(views: Collection<View>) = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            isBaselineAligned = false
            views.forEach {
                val params = it.layoutParams as LayoutParams
                params.marginEnd = dp(4)
                addView(it, params)
            }
        })
    }

    private fun textView() = TextView(context).apply {
        textSize = 15f
        setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurface, Color.BLACK))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        isSaveEnabled = false
        setTextIsSelectable(false)
    }

    private fun button(label: Int, primary: Boolean = false, action: () -> Unit) =
        buttonText(context.getString(label), primary, action)

    private fun buttonText(label: String, primary: Boolean = false, action: () -> Unit) = PanelButton(
        context, if (primary) com.google.android.material.R.attr.materialButtonStyle
        else com.google.android.material.R.attr.borderlessButtonStyle,
    ).apply {
        text = label
        isAllCaps = false
        letterSpacing = 0f
        cornerRadius = dp(8)
        if (!primary) {
            textSize = 13f
            insetTop = dp(5)
            insetBottom = dp(5)
        }
        minWidth = dp(48)
        minimumWidth = dp(48)
        setPadding(dp(8), paddingTop, dp(8), paddingBottom)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setOnClickListener { if (isEnabled) action() }
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(48))
    }

    private fun actionLabel(value: AiAction): Int = when (value) {
        AiAction.ASK -> R.string.ai_action_ask
        AiAction.PLAN -> R.string.ai_action_plan
        AiAction.POLISH -> R.string.ai_action_polish
        AiAction.REWRITE -> R.string.ai_action_rewrite
        AiAction.TRANSLATE -> R.string.ai_action_translate
    }

    private fun resolveColor(attribute: Int, fallback: Int): Int {
        val values = context.obtainStyledAttributes(intArrayOf(attribute))
        return values.getColor(0, fallback).also { values.recycle() }
    }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object { const val SELECTION_ACTION_ID = 1 }
}
