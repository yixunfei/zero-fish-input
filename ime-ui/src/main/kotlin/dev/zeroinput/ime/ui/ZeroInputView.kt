package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.ChineseScript
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.engine.api.EngineCapability
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.PageDirection
import dev.zeroinput.engine.api.GlideLayout
import dev.zeroinput.engine.api.GlideRequest
import dev.zeroinput.engine.api.GlideCandidate
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.CommitRecoveryAction
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.EditorInputOptions
import dev.zeroinput.ime.core.EditorLayout
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiConversation
import dev.zeroinput.ai.api.AiConversationSummary
import dev.zeroinput.ai.api.AiStreamEvent

class ZeroInputView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    var onKeyboardAction: (KeyboardAction) -> Unit = {}
    var onCancelHardwareKeys: () -> Unit = {}
    var onCandidateSelected: (Int, String) -> Unit = { _, _ -> }
    var onCandidatePageChanged: (PageDirection) -> Unit = {}
    var onCandidatesExpandedChanged: (Boolean) -> Unit = {}
    var onEmojiSelected: (EmojiEntry) -> Unit = {}
    var onSearchVisibilityChanged: (Boolean) -> Unit = {}
    var onSearchAction: (KeyboardAction) -> Unit = {}
    val isSearchEditing: Boolean get() = mode == PanelMode.EMOJI && emoji.isSearchActive
    val expressionRevision: Long? get() = if (!released && mode == PanelMode.EMOJI && !searchCandidatesExpanded)
        emoji.interactionRevision else null
    private var searchSnapshot = EngineSnapshot.Empty
    private var searchCandidatesExpanded = false
    var onExpressionFavoriteRequested: (EmojiEntry, Boolean) -> Unit = { _, _ -> }
    var onExpressionManagementRequested: (String?) -> Unit = {}
    var onSecureClipboardSelected: (String) -> Unit = {}
    var onShapeVisibilityChanged: (Boolean) -> Unit = {}
    var onShapeAction: (KeyboardAction) -> Unit = {}
    var onShapeChoice: (Int, String, () -> Boolean) -> Unit = { _, _, _ -> }
    var onShapeReset: () -> Unit = {}
    val isShapeLookupOpen: Boolean get() = mode == PanelMode.SHAPE_LOOKUP
    var onPrivateDraftRequested: (Boolean) -> Unit = {}
    var onPrivateDraftVisibilityChanged: (Boolean) -> Unit = {}
    var onPrivateDraftPreview: () -> Unit = {}
    var onPrivateDraftFinished: (PrivateDraftAction) -> Unit = {}
    val isPrivateDraftOpen: Boolean get() = mode == PanelMode.PRIVATE_DRAFT
    var onTextStegoRequested: () -> Unit = {}
    var onTextStegoVisibilityChanged: (Boolean) -> Unit = {}
    val isTextStegoOpen: Boolean get() = mode == PanelMode.TEXT_STEGO
    val textStegoPanel = StegoPanelView(context)
    /** Only an explicit request from the private draft can carry its text. */
    var onCipherRequested: (carryDraft: Boolean) -> Unit = {}
    var isCipherOpen: Boolean = false
        private set
    private var stegoReadOnly = false
    private val isStegoEditing get() = isTextStegoOpen && !stegoReadOnly
    private var stegoSnapshot = EngineSnapshot.Empty
    val isSecureClipboardOpen: Boolean get() = mode == PanelMode.SECURE_CLIPBOARD
    var onCopySelectionRequested: () -> Unit = {}
    var onPasteConfirmed: () -> Unit = {}
    var onPasteCancelled: () -> Unit = {}
    var onSettingsRequested: () -> Unit = {}
    var onHideKeyboardRequested: () -> Unit = {}
    var onCommitRecoveryRequested: (InputSessionState, CommitRecoveryAction) -> Unit = { _, _ -> }
    var onToolsNavigation: () -> Unit = { onUserInteraction() }
    var onGlideStarted: () -> Unit = {}
    var onGlideInterrupted: () -> Unit = {}
    var onGlideRequested: (GlideRequest, GlideLetterCase) -> Unit = { _, _ -> }
    var onGlideCandidateSelected: (GlideCandidate) -> Unit = {}
    private var glideEnabled = true
    private var glidePolicyAllowed = true
    private var activeGlideLayout: GlideLayout? = null
    private val glideSuggestionsActive get() = activeGlideLayout != null
    val availableGlideLayout: GlideLayout? get() = when {
        released || !glideEnabled || !glidePolicyAllowed || sensitive || currentPack != null || commitRecovery.hasPendingEdit ||
            mode != PanelMode.KEYBOARD || editorOptions.layout != EditorLayout.TEXT -> null
        currentLanguage == InputLanguage.ENGLISH -> GlideLayout.ENGLISH_QWERTY
        chineseLayout == ChineseKeyboardLayout.NINE_KEY && EngineCapability.NINE_KEY_PINYIN in capabilities -> GlideLayout.PINYIN_NINE_KEY
        doublePinyinScheme == DoublePinyinScheme.MICROSOFT -> GlideLayout.DOUBLE_PINYIN_MICROSOFT
        doublePinyinScheme == DoublePinyinScheme.ZIRANMA -> GlideLayout.DOUBLE_PINYIN_ZIRANMA
        else -> GlideLayout.PINYIN_QWERTY
    }
    var onPlacementRequested: (View) -> Unit = {}
    var onPanelExpansionChanged: () -> Unit = {}
    private var externalInsets = false
    var onClipboardGuardRequested: () -> Unit = {}
    var onClipboardImportRequested: () -> Unit = {}
    var onSecureClipboardManagementRequested: () -> Unit = {}
    var onSecureClipboardReloadRequested: () -> Unit = {}
    var onAiSubmit: (AiAction, String, String?) -> Unit = { _, _, _ -> }
    var onAiCancel: () -> Unit = {}
    var onAiInsert: (String, Boolean, List<Int>?) -> Unit = { _, _, _ -> }
    var onAiUseDraftSelection: (String, Int, Int) -> Unit = { _, _, _ -> }
    var onAiCandidateSelected: (Int, String) -> Unit = { _, _ -> }
    var onAiCandidatePageChanged: (PageDirection) -> Unit = {}
    var onAiThinkingVisibilityChanged: (Boolean) -> Unit = {}
    var onAiReasoningModeChanged: (dev.zeroinput.ai.api.AiReasoningMode) -> Unit = {}
    var onAiConversationsRequested: () -> Unit = {}
    var onAiConversationSelected: (String) -> Boolean = { false }
    var onAiConversationDeleted: (AiConversationSummary) -> Unit = {}
    var onAiNewConversation: () -> Unit = {}
    var onAiContextAction: (AiContextCommand) -> Unit = {}
    var onAiPageRequested: () -> Unit = {}
    var onAiPageSelected: (List<Int>) -> Unit = {}
    var onAiPageCancelled: () -> Unit = {}
    var onAiConversationRename: (AiConversationSummary) -> Unit = {}
    var onAiRenameCancelled: () -> Unit = {}
    var onAiModelSelected: (String) -> Unit = {}
    var onAiModelModeSelected: (Boolean) -> Unit = {}
    var onLocalModelSettings: () -> Unit = {}
    var onDictationPress: () -> Unit = {}
    var onDictationRelease: (Boolean) -> Unit = {}
    var onAiVisibilityChanged: (Boolean) -> Unit = {}
    var onAiDraftChanged: (KeyboardAction) -> Unit = {}
    var onAiDeviceAgentDraftChanged: (KeyboardAction) -> Unit = {}
    var onAiDeviceAgentTaskSubmitted: (String) -> Unit = {}
    var onAiSettingsRequested: () -> Unit = {}
    var onDisabledAiRequested: () -> Unit = {}
    var onAiAssistantRequested: () -> Unit = {}
    var onAiDeviceAgentRequested: () -> Unit = {}
    var onAiAddContentRequested: () -> Unit = {}
    var onAiImportContentRequested: () -> Unit = {}
    var onAiRemoveAttachment: (Int) -> Unit = {}
    val isAiOpen: Boolean get() = mode == PanelMode.AI
    val isAiEditing: Boolean get() = mode == PanelMode.AI && ai.editing
    val isAiDeviceAgentMode: Boolean get() = mode == PanelMode.AI && ai.isDeviceAgentMode
    private var aiSnapshot = EngineSnapshot.Empty
    private var aiCandidatesExpanded = false
    /**
     * Notifies the service about UI-only interactions (panel changes and
     * search toggles) that do not otherwise produce an [KeyboardAction].
     * The service uses this signal to invalidate pending authenticated
     * clipboard requests.
     */
    var onUserInteraction: () -> Unit = {}
    var onTouchStarted: () -> Unit = {}
    var onTouchFinished: () -> Unit = {}
    private var touching = false
    val modelRankingSurfaceAvailable: Boolean get() = !touching && mode == PanelMode.KEYBOARD && !manualTools

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) { touching = true; onTouchStarted() }
        return try { event.dispatchWithCancellation { super.dispatchTouchEvent(it) } } finally {
            // Android can split the two fingers between the header and key rows.
            // Disarm after dispatch so a second finger landing on Space is covered too.
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) keyboard.disarmSpaceDictation()
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                touching = false
                onTouchFinished()
                backNavigation.refresh()
            }
        }
    }
    var onClearCompositionRequested: () -> Boolean = { false }
    var onEngineRetryRequested: () -> Unit = {}
    var onScriptSwitchRequested: () -> Unit = {}
    var onLayoutSwitchRequested: () -> Unit = {}
    var onFuzzySwitchRequested: () -> Unit = {}
    var onFuzzySettingsRequested: () -> Unit = {}
    var onReadingSelected: (Int) -> Unit = {}
    var onReconvertRequested: () -> Unit = {}
    var onUndoSelectionRequested: () -> Unit = {}
    var onCompositionSelection: (dev.zeroinput.engine.api.CompositionSelection, String) -> Unit = { _, _ -> }
    var onHandwritingStrokesChanged: (List<FloatArray>) -> Unit = {}
    var onHandwritingCandidateSelected: (String) -> CommitTextResult = { CommitTextResult.REJECTED }
    var onHandwritingVisibilityChanged: (Boolean) -> Unit = {}
    var onHandwritingResourcesRequested: () -> Unit = {}
    val isHandwritingOpen: Boolean get() = mode == PanelMode.HANDWRITING
    val hasHandwritingStrokes: Boolean get() = isHandwritingOpen && handwriting.hasStrokes
    val handwritingRevision: Long get() = handwriting.revision
    fun containsHandwritingCandidate(value: String): Boolean = isHandwritingOpen && handwriting.containsCandidate(value)
    fun renderHandwritingCandidates(values: List<String>) { if (isHandwritingOpen) handwriting.renderCandidates(values, completed = true) }
    fun renderHandwritingFailure(resourceUnavailable: Boolean) {
        if (isHandwritingOpen) handwriting.showFailure(resourceUnavailable)
    }
    fun clearHandwriting() { handwriting.clear() }
    fun closeHandwriting() {
        if (isHandwritingOpen) showMode(PanelMode.KEYBOARD, userInitiated = false)
        else handwriting.clear()
    }

    private var mode = PanelMode.KEYBOARD
    // A service callback may restart input and select the very same mode on this view.
    private var panelRevision = 0L
    private fun isCurrentPanel(revision: Long) = !released && revision == panelRevision
    private var editorOptions = EditorInputOptions()
    private var manualTools = false
    private var released = false
    val canNavigateBack: Boolean get() = !released && (manualTools || mode != PanelMode.KEYBOARD || keyboard.canNavigateBack)
    private var availablePanelHeight = 0
    private var hostViewportHeight: Int? = null
    private var panelChromeHeight = 0
    private var panelExpansion = PanelExpansion.COMPACT
    private var workPanelDensity = WorkPanelDensity.STANDARD
    val isPanelExpanded: Boolean get() = panelExpansion != PanelExpansion.COMPACT
    private var lastViewport = -1
    private var viewportPlan = KeyboardViewportPolicy.resolve(0, 0, resources.displayMetrics.density, editing = false)
    private var engineStatus = InputEngineStatus.HIDDEN
    /** Rendered session status. */
    val renderedEngineStatus: InputEngineStatus get() = engineStatus
    private val languageButton = toolbarButton(
        context.getString(KeyboardLanguage(InputLanguage.CHINESE).labelResource),
        context.getString(R.string.language_switch),
    ) {
        if (!isAiOpen || isAiEditing) dispatchKeyboardAction(KeyboardAction.SwitchLanguage)
    }
    private val candidateStrip = CandidateStripView(context)
    private val commitRecovery = CommitRecoveryView(context).apply {
        onAction = { state, action -> onCommitRecoveryRequested(state, action) }
    }
    private val glideSuggestions = GlideSuggestionsView(context).apply {
        visibility = GONE
        onSelected = { onGlideCandidateSelected(it) }
        onCancelled = { clearGlideCandidates(); onUserInteraction() }
    }
    private val enginePreparation = EnginePreparationView(context)
    private val clipboardGuard = ClipboardGuardReminderView(context).apply { onRequested = { onClipboardGuardRequested() } }
    private val expandedCandidates = ExpandedCandidatesView(context)
    private var currentSnapshot = EngineSnapshot.Empty
    private var currentLanguage = InputLanguage.CHINESE
    private var currentPack: String? = null
    private var sensitive = false
    private var ordinaryCaseAllowed = false
    private var aiAvailable = false
    private var canReconvert = false
    private var renderedChineseOptions: ChineseInputOptions? = null
    private var lastChineseOptions: ChineseInputOptions? = null
    private var renderedHeader: HeaderState? = null
    private val reconvertButton = panelIconButton(context, android.R.drawable.ic_menu_revert, R.string.reconvert_last_word) {
        onReconvertRequested()
    }.apply { visibility = GONE }
    private val undoCandidateButton = panelIconButton(context, android.R.drawable.ic_menu_revert, R.string.undo_segment) {
        onUndoSelectionRequested()
    }.apply { visibility = GONE }
    private val scriptButton = toolbarButton(context.getString(R.string.script_short_simplified), context.getString(R.string.switch_chinese_script)) {
        onScriptSwitchRequested()
    }
    private val fuzzyButton = toolbarButton(context.getString(R.string.fuzzy_short), context.getString(R.string.fuzzy_toggle)) {
        onFuzzySwitchRequested()
    }
    private val keyboard = KeyboardPanel(context)
    private val readings = ReadingChoicesView(context).apply {
        onSelected = {
            if (!released && (mode == PanelMode.KEYBOARD || isAiEditing && !aiCandidatesExpanded)) {
                onReadingSelected(it)
            }
        }
    }
    private var chineseLayout = ChineseKeyboardLayout.FULL
    private var activeChinesePunctuation = true
    private var doublePinyinScheme = DoublePinyinScheme.OFF
    private var aiChineseOptions = ChineseInputOptions()
    private var aiLanguage = InputLanguage.CHINESE
    private var aiCapabilities: Set<EngineCapability> = emptySet()
    private var capabilities: Set<EngineCapability> = emptySet()
    private val keyboardContainer = LinearLayout(context).apply {
        orientation = HORIZONTAL
        addView(readings, LayoutParams(dp(60), keyboard.preferredHeight))
        addView(keyboard, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }
    private val layoutButton = toolbarButton(context.getString(R.string.layout_nine_short), context.getString(R.string.switch_keyboard_layout)) {
        onLayoutSwitchRequested()
    }
    private val emoji = EmojiPanelView(context)
    private val handwriting = HandwritingPanelView(context)
    private val secureClipboard = SecureClipboardPanelView(context)
    private val shapeLookup = ShapeLookupPanelView(context)
    private var shapeEditing = true
    private val privateDraft = PrivateDraftPanelView(context)
    private val commitFailureNotice = CommitFailureNotice(context)
    private var privateSnapshot = EngineSnapshot.Empty
    private val ai = AiWorkbenchPanelView(context)
    private val workInput = WorkPanelInputView(context).apply {
        draft.addView(privateDraft.inputRow, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }
    private val keyboardColumn = LinearLayout(context).apply {
        orientation = VERTICAL
        addView(workInput, LayoutParams(LayoutParams.MATCH_PARENT, 0))
        addView(keyboardContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val content = LinearLayout(context).apply {
        orientation = VERTICAL
        isBaselineAligned = false
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }
    private val returnButton = toolbarButton("⌨", context.getString(R.string.keyboard_return)) {
        navigateBack()
    }
    private val aiButton = aiEntryButton(context, ::requestAi)
        .apply { layoutParams = LayoutParams(dp(48), dp(48)) }
    private val dictationTouch = DictationTouch({ onDictationPress() }, { onDictationRelease(it) })
    private val dictationStatus = DictationStatus(context).apply {
        onCancel = { onDictationRelease(false) }
    }
    private var dictationEnabled = false
    val dictationSurfaceAvailable: Boolean get() =
        !released && mode == PanelMode.KEYBOARD && keyboard.isShown && keyboard.spaceDictation != null
    private val toolsButton = toolbarButton("☰", context.getString(R.string.keyboard_tools), ::showTools)
    private val retryButton = panelIconButton(context, android.R.drawable.ic_popup_sync, R.string.retry_engine) {
        if (manualTools && engineStatus == InputEngineStatus.FAILED) {
            manualTools = false
            refreshHeader()
            onEngineRetryRequested()
        }
    }.apply { visibility = GONE }
    private val stegoButton = toolbarButton(context.getString(R.string.stego_short), context.getString(R.string.stego_open)) {
        onTextStegoRequested()
    }
    private val cipherButton = toolbarButton(context.getString(R.string.cipher_short),
        context.getString(R.string.cipher_open), ::requestCipher).apply { filterTouchesWhenObscured = true }
    private val numbersButton = toolbarButton("123", context.getString(R.string.key_numbers)) {
        if (manualTools) navigateBack()
        keyboard.showNumbers()
    }
    private val emojiButton = toolbarButton("☺", context.getString(R.string.expression_smileys)) { toggleMode(PanelMode.EMOJI) }
    private val shapeButton = toolbarButton(context.getString(R.string.shape_short), context.getString(R.string.shape_open)) {
        if (!sensitive && editorOptions.layout == EditorLayout.TEXT) toggleMode(PanelMode.SHAPE_LOOKUP)
    }
    private val privateDraftButton = panelIconButton(context, R.drawable.ic_private_draft, R.string.private_draft_open) {
        onPrivateDraftRequested(!isPrivateDraftOpen)
    }.apply { filterTouchesWhenObscured = true }
    private val secureClipboardButton = panelIconButton(context, R.drawable.ic_lock, R.string.secure_clipboard_open) {
        toggleMode(PanelMode.SECURE_CLIPBOARD)
    }
    private var privateDraftEnabled = false
    private val copySelectionButton = panelIconButton(context, R.drawable.ic_copy_selection,
        R.string.secure_clipboard_copy_selection) {
        onCopySelectionRequested()
    }.apply { visibility = GONE; filterTouchesWhenObscured = true }
    private var copySelectionAvailable = false
    private val toolbarButtons = createToolbarButtons()
    private val toolbarRow = createToolbar()
    private var orders = ToolbarOrders(ToolbarLayout(), aiEnabled = true)
    private var toolbarOrder = orders.standard
    private val canOpenAi: Boolean get() = aiAvailable && orders.aiEnabled
    private val toolbar = android.widget.HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(toolbarRow)
    }
    private val expansionButton = panelIconButton(context, R.drawable.ic_panel_expand, R.string.panel_expand) {
        changePanelExpansion(if (isPanelExpanded) PanelExpansion.COMPACT else PanelExpansion.EXPANDED)
    }
    private val hideKeyboardButton = panelIconButton(context, R.drawable.ic_keyboard_hide, R.string.keyboard_hide) {
        onUserInteraction()
        onHideKeyboardRequested()
    }
    private val header = FrameLayout(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(KeyboardViewportPolicy.STACKED_HEADER_HEIGHT_DP))
        addView(toolbar, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48), Gravity.CENTER_VERTICAL))
        addView(textStegoPanel.choices, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48), Gravity.CENTER_VERTICAL)
            .apply { marginStart = dp(48); marginEnd = dp(48) })
        addView(returnButton, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.START or Gravity.CENTER_VERTICAL))
        addView(candidateStrip, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(glideSuggestions, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(commitRecovery, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(expansionButton, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
        addView(hideKeyboardButton, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
        addView(dictationStatus, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }
    private val backNavigation = PanelBackNavigation(this, { canNavigateBack }) { navigateBack() }

    // The direct and covered formats share one protected editing surface. Build the direct
    // form only on first use so opening a regular keyboard does not inflate its controls.
    private val cipherForm = lazy(LazyThreadSafetyMode.NONE) {
        CipherPanelView(context).also { form ->
            header.addView(form.choices, header.indexOfChild(textStegoPanel.choices),
                FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48), Gravity.CENTER_VERTICAL)
                    .apply { marginStart = dp(48); marginEnd = dp(48) })
            content.addView(form, content.indexOfChild(textStegoPanel))
            form.choices.isVisible = isCipherOpen
            form.isVisible = isCipherOpen
        }
    }
    val cipherPanel: CipherPanelView by cipherForm

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        invalidateRenderCaches()
        post { backNavigation.refresh() }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) cancelWindowInput()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        cancelWindowInput()
    }

    private fun cancelWindowInput() {
        dictationStatus.cancelPendingResult()
        cancelPendingSelectionCopy()
        onCancelHardwareKeys()
        // A selected word can still have queued letters after its row has disappeared.
        onGlideInterrupted()
        clearGlideCandidates()
    }

    override fun onDetachedFromWindow() {
        if (isAiDeviceAgentMode) clearAiSession()
        cancelWindowInput()
        keyboard.cancelPendingGestures()
        commitFailureNotice.clear()
        backNavigation.clear()
        super.onDetachedFromWindow()
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(resolveColor(com.google.android.material.R.attr.colorSurface, 0xfffafafa.toInt()))
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            if (externalInsets) return@setOnApplyWindowInsetsListener insets
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            if (view.paddingLeft != bars.left || view.paddingRight != bars.right || view.paddingBottom != bars.bottom) {
                view.setPadding(bars.left, 0, bars.right, bars.bottom)
                // Insets can arrive after InputMethodService has measured its
                // WRAP_CONTENT child. Re-run measurement with the new budget.
                view.requestLayout()
            }
            insets
        }
        addView(enginePreparation, LayoutParams(LayoutParams.MATCH_PARENT, enginePreparation.preferredHeight))
        addView(header)
        addView(clipboardGuard)
        content.addView(emoji)
        content.addView(handwriting)
        content.addView(secureClipboard)
        content.addView(shapeLookup)
        content.addView(privateDraft)
        content.addView(textStegoPanel)
        content.addView(ai)
        content.addView(keyboardColumn)
        content.addView(expandedCandidates, LayoutParams(LayoutParams.MATCH_PARENT, dp(214)))
        addView(content)
        bindCallbacks()
        showMode(PanelMode.KEYBOARD)
    }

    fun renderSession(state: InputSessionState) {
        commitRecovery.render(state.takeIf { it.commitFailure != null && !it.privacy.isSensitive })
        commitFailureNotice.render(state, pendingInHeader = commitRecovery.hasPendingEdit)
        if (currentLanguage != state.language || currentPack != state.languagePackKey || sensitive != state.privacy.isSensitive) {
            cancelPendingGestures()
            if (mode == PanelMode.CANDIDATES) showMode(PanelMode.KEYBOARD)
        }
        currentLanguage = state.language
        currentPack = state.languagePackKey
        sensitive = state.privacy.isSensitive
        ordinaryCaseAllowed = state.privacy.reason == dev.zeroinput.ime.core.privacy.PrivacyReason.NONE
        if (!ordinaryCaseAllowed) keyboard.applySentenceCase(false)
        glidePolicyAllowed = state.privacy.suggestionsAllowed &&
            (state.language != InputLanguage.ENGLISH || state.privacy.predictionsAllowed)
        aiAvailable = !state.privacy.isSensitive && state.privacy.suggestionsAllowed && state.privacy.independentAiAllowed
        if (!canOpenAi && mode == PanelMode.AI) showMode(PanelMode.KEYBOARD, userInitiated = false)
        canReconvert = state.canReconvert
        capabilities = state.engineDescriptor?.capabilities.orEmpty()
        if (glideSuggestionsActive && (currentSnapshot.rawInput != state.snapshot.rawInput ||
                currentSnapshot.composition != state.snapshot.composition || currentSnapshot.selection != state.snapshot.selection)) {
            clearGlideCandidates()
        }
        currentSnapshot = state.snapshot
        if (mode != PanelMode.AI && !isSearchEditing && !isShapeLookupOpen && !isPrivateDraftOpen && !isTextStegoOpen) {
            renderEditorLanguage()
            keyboard.setComposing(state.snapshot.isComposing)
            candidateStrip.render(state.snapshot)
        }
        updateKeyboardLayout()
        if (mode == PanelMode.CANDIDATES) {
            if (commitRecovery.hasPendingEdit || state.snapshot.candidates.isEmpty()) {
                showMode(PanelMode.KEYBOARD, userInitiated = false)
            }
            else expandedCandidates.render(state.snapshot)
        }
        if (mode != PanelMode.AI && !isSearchEditing && !state.snapshot.isComposing) expandedCandidates.clear()
        refreshHeader()
    }

    private fun renderEditorLanguage() {
        val label = context.getString(KeyboardLanguage(currentLanguage, currentPack != null).labelResource)
        languageButton.text = if (sensitive) "🔒" else label
        languageButton.contentDescription = context.getString(
            if (sensitive) R.string.language_sensitive_protection else R.string.language_switch,
        )
        keyboard.setLanguage(currentLanguage, currentPack != null)
        keyboard.setChinesePunctuation(!sensitive && activeChinesePunctuation && EngineCapability.PUNCTUATION_MODE in capabilities)
    }

    private fun renderDraftLanguage(state: InputSessionState?) {
        val language = state?.language ?: InputLanguage.ENGLISH
        val label = context.getString(KeyboardLanguage(language).labelResource)
        keyboard.setLanguage(language)
        val enabled = if (mode == PanelMode.AI) aiChineseOptions.chinesePunctuation else activeChinesePunctuation
        keyboard.setChinesePunctuation(enabled && EngineCapability.PUNCTUATION_MODE in state?.engineDescriptor?.capabilities.orEmpty())
        languageButton.text = label
        languageButton.contentDescription = context.getString(R.string.language_switch)
    }

    fun renderEngineStatus(status: InputEngineStatus) {
        engineStatus = status
        enginePreparation.render(status)
        candidateStrip.renderStatus(if (status == InputEngineStatus.PREPARING) InputEngineStatus.HIDDEN else status)
        refreshHeader()
    }

    /** Announces text only after the editor confirms a successful commit. */
    fun announceCommittedText(value: String) {
        if (value.isNotBlank()) candidateStrip.announceForAccessibility(value)
    }

    fun startEditor(options: EditorInputOptions, restarting: Boolean = false) {
        clearGlideCandidates()
        val preservePage = restarting && mode == PanelMode.KEYBOARD
        currentSnapshot = EngineSnapshot.Empty
        candidateStrip.render(currentSnapshot)
        commitRecovery.render(null)
        enginePreparation.resetEditor()
        editorOptions = options
        manualTools = false
        emoji.clearSession()
        handwriting.clear()
        keyboard.startEditor(options, restarting = preservePage)
        showMode(PanelMode.KEYBOARD, userInitiated = false)
    }

    fun applyAppearance(appearance: KeyboardAppearance, image: android.graphics.Bitmap? = null) {
        if (released) return
        invalidateRenderCaches()
        val value = appearance.sanitized()
        if (value.toolbar != orders.layout) {
            orders = ToolbarOrders(value.toolbar, orders.aiEnabled)
            val itemWidth = dp(value.toolbar.spacing.widthDp)
            for (index in 0 until toolbarRow.childCount) {
                val button = toolbarRow.getChildAt(index)
                button.layoutParams = button.layoutParams.apply { width = itemWidth }
            }
            refreshHeader()
        }
        keyboard.applyAppearance(value)
        expandedCandidates.applyAppearance(value.expandedCandidates)
        shapeLookup.applyAppearance(value.expandedCandidates)
        workPanelDensity = value.workPanelDensity
        ai.workPanelDensity = workPanelDensity
        setKeyboardHeight(value.height)
        applyBackgroundImage(value, image)
    }

    /** A late image must not rebuild the keyboard under a held key. */
    fun applyBackgroundImage(appearance: KeyboardAppearance, image: android.graphics.Bitmap?) {
        if (released) return
        val value = appearance.sanitized()
        val surface = resolveColor(com.google.android.material.R.attr.colorSurface, Color.GRAY)
        // Arbitrary user photos/colors must not compromise candidate and toolbar contrast.
        header.setBackgroundColor(if (value.background != KeyboardBackground.SOLID || value.backgroundColor != null)
            androidx.core.graphics.ColorUtils.setAlphaComponent(surface, 242) else Color.TRANSPARENT)
        background = KeyboardBackgroundDrawable(value, surface,
            resolveColor(com.google.android.material.R.attr.colorPrimaryContainer, Color.GRAY),
            image, resources.displayMetrics.density)
    }

    fun setCandidatesExpanded(expanded: Boolean) {
        if (released || isSearchEditing || mode == PanelMode.AI) return
        if (expanded && currentSnapshot.candidates.isNotEmpty()) showMode(PanelMode.CANDIDATES)
        else if (!expanded && mode == PanelMode.CANDIDATES) showMode(PanelMode.KEYBOARD)
    }

    fun setKeyboardHeight(height: KeyboardHeight) {
        keyboard.setHeight(height)
        readings.layoutParams = LayoutParams(dp(60), keyboard.preferredHeight)
        updatePanelLayout()
    }

    fun setExternalInsets(value: Boolean) {
        externalInsets = value
        if (value) setPadding(0, 0, 0, 0)
    }

    fun setLayoutHeightScale(value: Float) {
        keyboard.setHeightScale(value)
        readings.layoutParams = LayoutParams(dp(60), keyboard.preferredHeight)
        updatePanelLayout()
    }

    fun configureSoundEffects(value: Boolean) {
        keyboard.keySoundEffectsEnabled = value
    }

    fun configurePairedSymbols(value: Boolean) {
        keyboard.setPairedSymbolsEnabled(value)
    }

    fun configureGlide(enabled: Boolean) {
        glideEnabled = enabled
        updateGlideLayout()
    }

    private fun updateGlideLayout() {
        val layout = availableGlideLayout
        keyboard.configureGlide(layout)
        if (glideSuggestionsActive && activeGlideLayout != layout) clearGlideCandidates()
    }

    fun beginGlideRecognition() {
        activeGlideLayout = availableGlideLayout ?: return
        manualTools = false
        glideSuggestions.beginRecognition()
        refreshHeader()
    }

    fun renderGlideCandidates(values: List<GlideCandidate>, failed: Boolean = false) {
        if (glideSuggestionsActive && activeGlideLayout == availableGlideLayout) glideSuggestions.render(values, failed)
    }

    fun clearGlideCandidates() {
        if (!glideSuggestionsActive) return
        activeGlideLayout = null
        glideSuggestions.clear()
        refreshHeader()
    }

    fun renderClipboardGuard(enabled: Boolean, changed: Boolean) { clipboardGuard.render(enabled, changed) }

    internal fun setHostViewportHeight(height: Int) { hostViewportHeight = height.coerceAtLeast(0) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val requestedLimit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            naturalViewportHeight()
        } else {
            MeasureSpec.getSize(heightMeasureSpec)
        }
        // The previous IME root height is the collapsed window, not a limit on
        // its next layout. Only the current parent measure spec is authoritative.
        val parentLimit = requestedLimit
        // Insets are part of this view's measured size. Reserve them before
        // measuring children so the keyboard cannot extend below the IME window.
        val insetHeight = paddingTop + paddingBottom
        val contentLimit = (parentLimit - insetHeight).coerceAtLeast(0)
        val contentWidth = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        arrangeToolbar(contentWidth)
        val plan = KeyboardViewportPolicy.resolve(
            widthPx = contentWidth,
            // LinearLayout's second pass offers the collapsed child height.
            // Keep layout decisions tied to the host window to avoid oscillation.
            heightPx = hostViewportHeight?.let { (it - insetHeight).coerceAtLeast(0) } ?: contentLimit,
            density = resources.displayMetrics.density,
            editing = isDetailEditing(),
        )
        applyViewportPlan(plan)
        val viewportHeight = hostViewportHeight?.let { (it - insetHeight).coerceAtLeast(0) } ?: contentLimit
        val limit = if (plan.landscapeKeyboard && panelExpansion != PanelExpansion.FULLSCREEN) {
            val typingMinimum = when {
                workInput.isVisible -> keyboard.preferredHeight + dp(144)
                isLookupTyping && !plan.splitDetailPanel ->
                    header.layoutParams.height + dp(PanelSizePolicy.LOOKUP_ROW_DP) + keyboard.preferredHeight
                else -> 0
            }
            minOf(contentLimit, maxOf(viewportHeight - dp(48), minOf(typingMinimum, viewportHeight)))
        } else contentLimit
        val reminder = if (clipboardGuard.isVisible) dp(48) else 0
        val preparationHeight = if (enginePreparation.isVisible) enginePreparation.preferredHeight else 0
        panelChromeHeight = header.layoutParams.height + reminder + preparationHeight
        availablePanelHeight = limit
        val bodyLimit = (limit - panelChromeHeight).coerceAtLeast(0)
        if (bodyLimit != lastViewport) {
            lastViewport = bodyLimit
            updatePanelLayout()
        }
        val outerLimit = (limit + insetHeight).coerceAtMost(parentLimit)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(outerLimit, MeasureSpec.AT_MOST))
        // FrameLayout may retain a larger WRAP_CONTENT child measurement while
        // the IME window is resized for navigation-bar insets. Clamp the final
        // outer size as well as the child budget to avoid stale overflow.
        if (measuredHeight > outerLimit) setMeasuredDimension(measuredWidth, outerLimit)
    }

    fun renderChineseOptions(options: ChineseInputOptions) {
        lastChineseOptions = options
        if (renderedChineseOptions == options) return
        renderedChineseOptions = options
        val label = context.getString(if (options.script == ChineseScript.SIMPLIFIED)
            R.string.script_short_simplified else R.string.script_short_traditional)
        if (scriptButton.text != label) scriptButton.text = label
        fuzzyButton.isSelected = options.effectiveFuzzyPinyinMask != 0
        fuzzyButton.contentDescription = context.getString(when {
            fuzzyButton.isSelected -> R.string.fuzzy_disable
            else -> R.string.fuzzy_enable
        })
        ViewCompat.setStateDescription(fuzzyButton, context.getString(
            if (fuzzyButton.isSelected) R.string.fuzzy_enabled_state else R.string.fuzzy_disabled_state))
        fuzzyButton.setTextColor(resolveColor(if (fuzzyButton.isSelected)
            com.google.android.material.R.attr.colorPrimary else com.google.android.material.R.attr.colorOnSurface, Color.BLACK))
    }

    fun renderActiveLayout(layout: ChineseKeyboardLayout, chinesePunctuation: Boolean = true) {
        chineseLayout = layout
        if (activeChinesePunctuation != chinesePunctuation) {
            activeChinesePunctuation = chinesePunctuation
            if (mode == PanelMode.KEYBOARD || mode == PanelMode.CANDIDATES) renderEditorLanguage()
        }
        updateKeyboardLayout()
    }

    fun renderActiveDoublePinyin(scheme: DoublePinyinScheme) {
        doublePinyinScheme = scheme
        updateKeyboardLayout()
    }

    private fun updateKeyboardLayout() {
        updateGlideLayout()
        if (mode == PanelMode.AI) {
            val chinese = aiLanguage == InputLanguage.CHINESE
            val nineKey = chinese && aiChineseOptions.keyboardLayout == ChineseKeyboardLayout.NINE_KEY &&
                EngineCapability.NINE_KEY_PINYIN in aiCapabilities
            keyboard.setKeyboardLayout(if (nineKey) ChineseKeyboardLayout.NINE_KEY else ChineseKeyboardLayout.FULL)
            keyboard.setDoublePinyinScheme(if (chinese && !nineKey) aiChineseOptions.effectiveDoublePinyinScheme else DoublePinyinScheme.OFF)
            readings.render(if (nineKey) aiSnapshot else null)
            return
        }
        val nineKey = currentLanguage == InputLanguage.CHINESE && currentPack == null && !sensitive &&
            chineseLayout == ChineseKeyboardLayout.NINE_KEY && EngineCapability.NINE_KEY_PINYIN in capabilities &&
            mode != PanelMode.EMOJI && mode != PanelMode.AI && !isShapeLookupOpen && !isPrivateDraftOpen && !isTextStegoOpen &&
            editorOptions.layout == EditorLayout.TEXT
        keyboard.setKeyboardLayout(if (nineKey) ChineseKeyboardLayout.NINE_KEY else ChineseKeyboardLayout.FULL)
        keyboard.setDoublePinyinScheme(if (currentLanguage == InputLanguage.CHINESE && currentPack == null &&
            !sensitive && !nineKey && mode != PanelMode.EMOJI && mode != PanelMode.AI && !isShapeLookupOpen && !isPrivateDraftOpen && !isTextStegoOpen &&
            editorOptions.layout == EditorLayout.TEXT) doublePinyinScheme else DoublePinyinScheme.OFF)
        readings.render(if (nineKey) currentSnapshot else null)
        val label = context.getString(if (nineKey) R.string.layout_full_short else R.string.layout_nine_short)
        if (layoutButton.text != label) layoutButton.text = label
    }

    val acceptsSentenceCase: Boolean get() = !released && mode == PanelMode.KEYBOARD && !manualTools &&
        ordinaryCaseAllowed && !sensitive && currentLanguage == InputLanguage.ENGLISH && currentPack == null &&
        !currentSnapshot.isComposing && editorOptions.layout == EditorLayout.TEXT

    fun applySentenceCase(enabled: Boolean) = keyboard.applySentenceCase(enabled && acceptsSentenceCase)

    fun cancelPendingGestures() {
        onCancelHardwareKeys()
        cancelPendingSelectionCopy()
        keyboard.cancelPendingGestures()
        candidateStrip.cancelPendingInputEvents()
        cipherButton.cancelPendingInputEvents()
        if (isCipherOpen) cipherPanel.cancelPendingGestures()
        if (isPrivateDraftOpen) privateDraft.cancelPendingGestures()
        if (mode == PanelMode.AI) ai.cancelCandidateGestures()
        expandedCandidates.cancelPendingInputEvents()
        readings.cancelPendingInputEvents()
        if (commitRecovery.hasPendingEdit) commitRecovery.cancelPendingInputEvents()
        if (mode == PanelMode.EMOJI) emoji.cancelPendingGestures()
        if (isHandwritingOpen) handwriting.cancelPendingInputEvents()
        if (isShapeLookupOpen) shapeLookup.cancelPendingInputEvents()
    }

    /** Retire both public bindings and callbacks before replacing the themed view. */
    fun release() {
        dictationStatus.cancelPendingResult()
        releaseMessagePanels()
        background = null
        emoji.clearSession()
        released = true
        backNavigation.clear()
        enginePreparation.render(InputEngineStatus.HIDDEN)
        cancelPendingGestures()
        onKeyboardAction = {}
        onCancelHardwareKeys = {}
        onCandidateSelected = { _, _ -> }
        onCandidatePageChanged = {}
        onCandidatesExpandedChanged = {}
        onEmojiSelected = {}
        onSearchVisibilityChanged = {}
        onSearchAction = {}
        onExpressionFavoriteRequested = { _, _ -> }
        onExpressionManagementRequested = {}
        onSecureClipboardSelected = {}
        onShapeVisibilityChanged = {}
        onShapeAction = {}
        onShapeChoice = { _, _, _ -> }
        onShapeReset = {}
        onPrivateDraftRequested = {}
        onPrivateDraftVisibilityChanged = {}
        onPrivateDraftPreview = {}
        onPrivateDraftFinished = {}
        privateDraft.render("", hasInput = false, busy = false, showFull = false)
        privateSnapshot = EngineSnapshot.Empty
        onCopySelectionRequested = {}
        onCopyConfirmationAction = {}
        onCopyConfirmationCancelled = {}
        onPasteConfirmed = {}
        onPasteCancelled = {}
        onSettingsRequested = {}
        onHideKeyboardRequested = {}
        onCommitRecoveryRequested = { _, _ -> }
        commitRecovery.render(null)
        commitRecovery.visibility = GONE
        onToolsNavigation = {}
        onGlideStarted = {}
        onGlideInterrupted = {}
        onGlideRequested = { _, _ -> }
        onGlideCandidateSelected = {}
        clearGlideCandidates()
        onPlacementRequested = {}
        onPanelExpansionChanged = {}
        onClipboardGuardRequested = {}
        onClipboardImportRequested = {}
        onSecureClipboardManagementRequested = {}
        onSecureClipboardReloadRequested = {}
        clearAiCallbacks()
        onUserInteraction = {}
        keyboard.onPageChanged = {}
        onTouchStarted = {}
        onTouchFinished = {}
        touching = false
        onClearCompositionRequested = { false }
        onEngineRetryRequested = {}
        onScriptSwitchRequested = {}
        onLayoutSwitchRequested = {}
        onFuzzySwitchRequested = {}
        onFuzzySettingsRequested = {}
        onReadingSelected = {}
        onReconvertRequested = {}
        onUndoSelectionRequested = {}
        onCompositionSelection = { _, _ -> }
        onHandwritingStrokesChanged = {}
        onHandwritingCandidateSelected = { CommitTextResult.REJECTED }
        onHandwritingVisibilityChanged = {}
        onHandwritingResourcesRequested = {}
        currentSnapshot = EngineSnapshot.Empty
        aiSnapshot = EngineSnapshot.Empty
        candidateStrip.render(currentSnapshot)
        expandedCandidates.clear()
        readings.render(null)
        emoji.clearSession()
        handwriting.clear()
        secureClipboard.setPanelVisible(false)
        secureClipboard.render(false, emptyList())
        secureClipboard.renderCopyAvailable(false)
        secureClipboard.renderCopyConfirmation(null)
        secureClipboard.renderPasteConfirmation(false)
        ai.reset()
        aiAvailable = false
        aiButton.renderAiEntryAvailability(false)
        candidateStrip.renderAiEntry(available = false, visible = false)
    }

    private fun releaseMessagePanels() {
        onTextStegoRequested = {}
        onTextStegoVisibilityChanged = {}
        stegoSnapshot = EngineSnapshot.Empty
        textStegoPanel.clear()
        textStegoPanel.onAction = {}
        textStegoPanel.onCaret = {}
        onCipherRequested = {}
        isCipherOpen = false
        if (!cipherForm.isInitialized()) return
        cipherPanel.clear()
        cipherPanel.onAction = {}
        cipherPanel.onCaret = {}
        cipherPanel.isVisible = false
        cipherPanel.choices.isVisible = false
    }

    private fun clearAiCallbacks() {
        onAiSubmit = { _, _, _ -> }
        onAiCancel = {}
        onAiInsert = { _, _, _ -> }
        onAiUseDraftSelection = { _, _, _ -> }
        onAiCandidateSelected = { _, _ -> }
        onAiCandidatePageChanged = {}
        onAiThinkingVisibilityChanged = {}
        onAiReasoningModeChanged = {}
        onAiConversationsRequested = {}
        onAiConversationSelected = { false }
        onAiConversationDeleted = {}
        onAiNewConversation = {}
        onAiContextAction = {}
        onAiPageRequested = {}
        onAiPageSelected = {}
        onAiPageCancelled = {}
        onAiConversationRename = {}
        onAiRenameCancelled = {}
        onAiModelSelected = {}
        onAiModelModeSelected = {}
        onLocalModelSettings = {}
        onDictationPress = {}
        onDictationRelease = {}
        onAiVisibilityChanged = {}
        onAiDraftChanged = {}
        onAiSettingsRequested = {}
        onDisabledAiRequested = {}
        onAiAssistantRequested = {}
        onAiDeviceAgentRequested = {}
        onAiDeviceAgentDraftChanged = {}
        onAiDeviceAgentTaskSubmitted = {}
        onAiAddContentRequested = {}
        onAiImportContentRequested = {}
        onAiRemoveAttachment = {}
    }

    fun renderExpressions(allowed: Boolean, data: PersonalExpressionsUi, recent: List<String>) {
        emoji.renderPersonal(allowed, data, recent)
    }

    fun clearExpressionSession() { emoji.clearSession() }

    fun renderSearchDraft(text: String, state: InputSessionState) {
        if (!isSearchEditing) return
        commitFailureNotice.render(state)
        searchSnapshot = state.snapshot
        val composition = state.snapshot.composition
        val committed = text.dropLast(composition.length)
        val offset = searchCaret?.offset?.coerceIn(0, committed.length) ?: committed.length
        emoji.renderQuery(committed.substring(0, offset) + composition + committed.substring(offset))
        searchCaret?.let { emoji.renderCaret(it, composition.length) }
        candidateStrip.render(state.snapshot)
        keyboard.setComposing(state.snapshot.isComposing)
        renderDraftLanguage(state)
        if (searchCandidatesExpanded) {
            if (state.snapshot.candidates.isEmpty()) setSearchCandidatesExpanded(false)
            else expandedCandidates.render(state.snapshot)
        }
        refreshHeader()
    }

    fun renderImportAvailable(available: Boolean) = secureClipboard.renderImportAvailable(available)

    fun renderSecureClipboard(
        enabled: Boolean, items: List<SecureClipboardItemUi>, failed: Boolean = false, loading: Boolean = false,
    ) {
        secureClipboard.render(enabled, items, failed, loading)
    }

    fun renderShapeLookup(query: String, seed: String?, choices: List<ShapeChoice>,
                          loading: Boolean, failed: Boolean) {
        if (!isShapeLookupOpen) return
        shapeLookup.render(query, seed, choices, loading, failed)
        if (shapeEditing != (seed == null)) {
            // Neither a query press nor a key held while browsing can resume on return.
            cancelPendingGestures()
            shapeEditing = seed == null
            setPanelVisible(keyboardColumn, shapeEditing)
            updatePanelLayout()
        }
    }

    fun renderPrivateDraftSetting(enabled: Boolean) {
        privateDraftEnabled = enabled
        updatePrivateDraftLabel()
    }

    fun openPrivateDraft() = showMode(PanelMode.PRIVATE_DRAFT, userInitiated = false)
    fun openTextStego() {
        if (!isTextStegoOpen) showMode(PanelMode.TEXT_STEGO, userInitiated = false)
    }

    fun openCipher() {
        if (!isTextStegoOpen) showMode(PanelMode.TEXT_STEGO, userInitiated = false, cipher = true)
    }

    fun renderTextStegoInput(state: InputSessionState?, readOnly: Boolean = false) {
        if (!isTextStegoOpen) return
        stegoReadOnly = readOnly
        setPanelVisible(keyboardColumn, isStegoEditing)
        updatePanelLayout()
        commitFailureNotice.render(state)
        stegoSnapshot = state?.snapshot ?: EngineSnapshot.Empty
        candidateStrip.render(stegoSnapshot)
        renderDraftLanguage(state)
        keyboard.setComposing(stegoSnapshot.isComposing)
        refreshHeader()
    }

    private var searchCaret: DraftCaretUi? = null
    fun renderSearchDraftCaret(value: DraftCaretUi) { searchCaret = value }
    fun renderPrivateDraftCaret(value: DraftCaretUi) { privateDraft.renderCaret(value) }
    fun renderAiDraftCaret(value: DraftCaretUi, deviceTask: Boolean = false) {
        if (!released && isAiOpen && isAiDeviceAgentMode == deviceTask) ai.renderDraftCaret(value)
    }

    fun renderPrivateDraft(
        text: String, hasInput: Boolean, state: InputSessionState, busy: Boolean, showFull: Boolean,
        canFinish: Boolean = hasInput, saveOnSubmit: Boolean = true,
    ) {
        if (!isPrivateDraftOpen) return
        // A failed save can resume the same draft. Also retire presses that began while it was busy.
        if (privateDraft.isSaving != busy) cancelPendingGestures()
        commitFailureNotice.render(state)
        privateSnapshot = if (busy) EngineSnapshot.Empty else state.snapshot
        privateDraft.render(text, hasInput, busy, showFull, canFinish, saveOnSubmit)
        candidateStrip.render(privateSnapshot)
        renderDraftLanguage(state)
        keyboard.setComposing(privateSnapshot.isComposing)
        refreshHeader()
    }

    private fun updatePrivateDraftLabel() {
        val label = when {
            isPrivateDraftOpen -> R.string.private_draft_disable
            privateDraftEnabled -> R.string.private_draft_edit
            else -> R.string.private_draft_open
        }
        privateDraftButton.contentDescription = context.getString(label)
        androidx.appcompat.widget.TooltipCompat.setTooltipText(privateDraftButton, privateDraftButton.contentDescription)
    }

    fun renderAiContext(value: dev.zeroinput.ai.api.AiContextState) { ai.renderContext(value) }
    fun renderAiHistoryStatus(saving: Boolean, loading: Boolean, failed: Boolean) {
        ai.renderHistoryStatus(saving, loading, failed)
    }
    fun renderAiPage(texts: List<String>?, incomplete: Boolean = false, loading: Boolean = false) {
        ai.renderPage(texts, incomplete, loading)
    }
    fun clearAiPage() { ai.clearPage() }
    fun renderAiRenaming(value: Boolean) {
        // Title and question reuse the same draft view, even while editing stays active.
        if (isAiOpen && ai.renaming != value) cancelPendingGestures()
        ai.renderRenaming(value)
    }

    fun renderAi(event: AiStreamEvent) { ai.render(event) }

    fun setAiThinkingVisible(value: Boolean) { ai.setThinkingVisible(value) }

    fun renderAiModels(models: List<String>, selected: String?) { ai.renderModels(models, selected) }
    fun renderLocalModelMode(local: Boolean) { ai.renderLocalModelMode(local) }

    fun renderAiFeatureEnabled(enabled: Boolean) {
        if (released || enabled == orders.aiEnabled) return
        orders = ToolbarOrders(orders.layout, enabled)
        renderedHeader = null
        if (!enabled && isAiOpen) showMode(PanelMode.KEYBOARD, userInitiated = false)
        else refreshHeader()
    }

    fun renderDictationAvailability(enabled: Boolean) {
        if (dictationEnabled == enabled) return
        dictationEnabled = enabled
        updateSpaceDictation()
    }

    fun renderDictationProgress(seconds: Int?, transcribing: Boolean = false, preparing: Boolean = false, loading: Boolean = false) {
        dictationStatus.render(seconds, transcribing, preparing, loading)
    }

    private fun updateSpaceDictation() {
        val visible = dictationEnabled && mode == PanelMode.KEYBOARD && !sensitive && !commitRecovery.hasPendingEdit
        keyboard.spaceDictation = if (visible) dictationTouch else null
        if (!visible) {
            dictationStatus.cancelPendingResult()
            renderDictationProgress(null)
        }
    }

    fun renderAiImportedContent(available: Boolean, names: List<String>) {
        ai.renderImportedContent(available, names)
        updatePanelLayout()
    }

    fun clearAiSession(keepLocalPanel: Boolean = false) {
        if (isAiOpen) cancelPendingGestures()
        aiSnapshot = EngineSnapshot.Empty
        ai.reset()
        aiCandidatesExpanded = false
        if (mode == PanelMode.AI) {
            if (keepLocalPanel) {
                ai.renderLocalModelMode(true)
                ai.setEditing(true)
            } else showMode(PanelMode.KEYBOARD, userInitiated = false)
        }
    }

    fun renderAiDraft(text: String, state: InputSessionState, preedit: String = "",
        options: ChineseInputOptions = ChineseInputOptions()) {
        if (!released && isAiOpen && !isAiDeviceAgentMode) renderActiveAiDraft(text, state, preedit, options)
    }

    fun setAiDeviceAgentMode(value: Boolean) {
        if (released || !isAiOpen || isAiDeviceAgentMode == value) return
        cancelPendingGestures()
        if (aiCandidatesExpanded) setAiCandidatesExpanded(false)
        aiSnapshot = EngineSnapshot.Empty
        ai.renderCandidates(aiSnapshot)
        keyboard.setComposing(false)
        ai.setDeviceAgentMode(value)
        updateKeyboardLayout()
    }

    fun renderAiDeviceResult(message: String) {
        if (released || !isAiDeviceAgentMode || message.length > dev.zeroinput.ai.api.DeviceAgentLimits.MAX_MESSAGE_CHARS) return
        cancelPendingGestures()
        if (aiCandidatesExpanded) setAiCandidatesExpanded(false)
        aiSnapshot = EngineSnapshot.Empty
        ai.renderCandidates(aiSnapshot)
        ai.showDeviceResult(message)
    }

    fun renderAiDeviceAgentDraft(text: String, state: InputSessionState, preedit: String = "",
        options: ChineseInputOptions = ChineseInputOptions()) {
        if (!released && isAiDeviceAgentMode) renderActiveAiDraft(text, state, preedit, options)
    }

    private fun renderActiveAiDraft(text: String, state: InputSessionState, preedit: String, options: ChineseInputOptions) {
        commitFailureNotice.render(state)
        aiChineseOptions = options
        aiLanguage = state.language
        aiCapabilities = state.engineDescriptor?.capabilities.orEmpty()
        ai.renderDraft(text, state.language, preedit)
        aiSnapshot = state.snapshot
        ai.renderCandidates(state.snapshot)
        if (aiCandidatesExpanded) {
            if (state.snapshot.candidates.isEmpty()) setAiCandidatesExpanded(false)
            else expandedCandidates.render(state.snapshot)
        }
        keyboard.setComposing(state.snapshot.isComposing)
        renderDraftLanguage(state)
        updateKeyboardLayout()
        updatePanelLayout()
        refreshHeader()
    }

    fun renderAiConversations(values: List<AiConversationSummary>) { ai.renderConversations(values) }

    fun renderAiConversation(value: AiConversation?) { ai.renderConversation(value) }
    fun renderAiSaveState(value: dev.zeroinput.ai.api.AiConversationSaveState) { ai.renderSaveState(value) }
    fun renderAiLoadState(value: dev.zeroinput.ai.api.AiConversationLoadState) { ai.renderLoadState(value) }
    fun startAiChatDraft() { ai.setEditing(true) }
    fun discardAiConversationHistory() { ai.discardConversationHistory() }

    /** An old press cannot authorize a read of a new selection, even one of the same length. */
    fun cancelPendingSelectionCopy() {
        copySelectionButton.cancelPendingInputEvents()
        secureClipboard.cancelPendingSelectionCopy()
    }

    fun renderCopySelectionAvailable(available: Boolean) {
        copySelectionAvailable = available
        secureClipboard.renderCopyAvailable(available)
        updateCopySelectionButton()
    }

    var onCopyConfirmationAction: () -> Unit = {}
    var onCopyConfirmationCancelled: () -> Unit = {}

    fun renderCopyConfirmation(state: ClipboardCopyUi?) {
        secureClipboard.renderCopyConfirmation(state)
        if (state != null && mode != PanelMode.SECURE_CLIPBOARD) {
            showMode(PanelMode.SECURE_CLIPBOARD, userInitiated = false)
        }
    }

    private fun updateCopySelectionButton() {
        val visible = !sensitive && copySelectionAvailable && showShortcut(ToolbarAction.COPY_SELECTION) &&
            (mode == PanelMode.KEYBOARD || mode == PanelMode.SECURE_CLIPBOARD)
        if (!visible && copySelectionButton.isVisible) copySelectionButton.cancelPendingInputEvents()
        copySelectionButton.isVisible = visible
    }

    fun renderPasteConfirmation(visible: Boolean) {
        secureClipboard.renderPasteConfirmation(visible)
        if (visible) showMode(PanelMode.SECURE_CLIPBOARD, userInitiated = false)
    }

    fun returnToKeyboard() {
        manualTools = false
        showMode(PanelMode.KEYBOARD)
    }

    fun closeAuxiliaryInput() {
        if (isPrivateDraftOpen || isShapeLookupOpen || isTextStegoOpen) showMode(PanelMode.KEYBOARD, userInitiated = false)
    }

    /** Return one UI level; the service hides the IME only at the keyboard root. */
    fun navigateBack(): Boolean {
        if (!canNavigateBack) return false
        cancelPendingGestures()
        when {
            manualTools -> { onUserInteraction(); manualTools = false; refreshHeader() }
            isSearchEditing && searchCandidatesExpanded -> { onUserInteraction(); setSearchCandidatesExpanded(false) }
            mode == PanelMode.AI && ai.dismissMoreMenu() -> onUserInteraction()
            mode == PanelMode.AI && aiCandidatesExpanded -> { onUserInteraction(); setAiCandidatesExpanded(false) }
            mode == PanelMode.EMOJI && emoji.closeSearch() -> Unit
            isShapeLookupOpen && shapeLookup.dismissDetail() -> Unit
            isShapeLookupOpen && !shapeEditing -> onShapeReset()
            isPrivateDraftOpen -> onHideKeyboardRequested()
            mode != PanelMode.KEYBOARD -> showMode(PanelMode.KEYBOARD)
            else -> return keyboard.navigateBack()
        }
        return true
    }

    private fun createToolbarButtons(): Map<ToolbarAction, View> = mapOf(
        ToolbarAction.SHAPE to shapeButton,
        ToolbarAction.STEGO to stegoButton,
        ToolbarAction.CIPHER to cipherButton,
        ToolbarAction.PRIVATE_DRAFT to privateDraftButton,
        ToolbarAction.VAULT to secureClipboardButton,
        ToolbarAction.AI to aiButton,
        ToolbarAction.MORE to toolsButton,
        ToolbarAction.NUMBERS to numbersButton,
        ToolbarAction.EMOJI to emojiButton,
        ToolbarAction.COPY_SELECTION to copySelectionButton,
        ToolbarAction.HANDWRITING to panelIconButton(context, android.R.drawable.ic_menu_edit, R.string.handwriting_open) {
            toggleMode(PanelMode.HANDWRITING)
        },
        ToolbarAction.LANGUAGE to languageButton,
        ToolbarAction.LAYOUT to layoutButton,
        ToolbarAction.SCRIPT to scriptButton,
        ToolbarAction.FUZZY to fuzzyButton,
        ToolbarAction.PLACEMENT to panelIconButton(context, android.R.drawable.ic_menu_crop, R.string.keyboard_placement) {
            onPlacementRequested(toolbar)
        },
        ToolbarAction.SETTINGS to toolbarButton("⚙", context.getString(R.string.keyboard_settings)) { onSettingsRequested() },
    )

    private fun createToolbar(): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, dp(48))
        ToolbarAction.entries.forEach {
            addView(toolbarButtons.getValue(it), LayoutParams(dp(48), dp(48)))
            if (it == ToolbarAction.HANDWRITING) {
                addView(reconvertButton, LayoutParams(dp(48), dp(48)))
                addView(undoCandidateButton, LayoutParams(dp(48), dp(48)))
                addView(retryButton, LayoutParams(dp(48), dp(48)))
            }
        }
    }

    private fun showTools() {
        if (isPrivateDraftOpen || isTextStegoOpen) return
        val revision = panelRevision
        onToolsNavigation()
        if (!isCurrentPanel(revision)) return
        if (mode == PanelMode.AI) setAiCandidatesExpanded(false)
        if (isSearchEditing) setSearchCandidatesExpanded(false)
        manualTools = true
        toolbar.scrollTo(0, 0)
        refreshHeader()
    }

    private fun bindCallbacks() {
        keyboard.onGlideStarted = { onGlideStarted() }
        keyboard.onGlideRequest = { request, letterCase -> onGlideRequested(request, letterCase) }
        keyboard.onAction = ::dispatchKeyboardAction
        keyboard.onUserInteraction = { onUserInteraction() }
        keyboard.onPageChanged = {
            if (workInput.isVisible) updatePanelLayout()
            refreshHeader()
        }
        keyboard.onClearComposition = {
            if (mode == PanelMode.EMOJI && emoji.isSearchActive) {
                onUserInteraction()
                onClearCompositionRequested()
            } else onClearCompositionRequested()
        }
        candidateStrip.onCandidateSelected = ::selectVisibleCandidate
        candidateStrip.onCompositionSelection = { selection, input -> onCompositionSelection(selection, input) }
        candidateStrip.onExpandRequested = {
            if (isSearchEditing) setSearchCandidatesExpanded(!searchCandidatesExpanded)
            else if (mode == PanelMode.AI) setAiCandidatesExpanded(!aiCandidatesExpanded)
            else if (mode == PanelMode.CANDIDATES) showMode(PanelMode.KEYBOARD)
            else if (currentSnapshot.candidates.isNotEmpty()) showMode(PanelMode.CANDIDATES)
        }
        candidateStrip.onRetryRequested = { onEngineRetryRequested() }
        candidateStrip.onAiRequested = ::requestAi
        candidateStrip.onReconvertRequested = { onReconvertRequested() }
        candidateStrip.onToolsRequested = ::showTools
        expandedCandidates.onCandidateSelected = ::selectVisibleCandidate
        expandedCandidates.onPageChanged = {
            if (mode == PanelMode.AI) onAiCandidatePageChanged(it) else onCandidatePageChanged(it)
        }
        candidateStrip.onPageChanged = { onCandidatePageChanged(it) }
        emoji.onEmojiSelected = { if (mode == PanelMode.EMOJI) onEmojiSelected(it) }
        emoji.onFavoriteRequested = { entry, selected ->
            if (mode == PanelMode.EMOJI) onExpressionFavoriteRequested(entry, selected)
        }
        emoji.onManageRequested = { if (mode == PanelMode.EMOJI) onExpressionManagementRequested(it) }
        emoji.onSearchModeChanged = { searchActive ->
            onCancelHardwareKeys()
            searchCaret = null
            searchSnapshot = EngineSnapshot.Empty
            searchCandidatesExpanded = false
            onSearchVisibilityChanged(searchActive && mode == PanelMode.EMOJI)
            updateEmojiSearchLayout(searchActive)
            refreshHeader()
        }
        emoji.onCaretRequested = { if (isSearchEditing) dispatchKeyboardAction(it) }
        emoji.onUserInteraction = { onUserInteraction() }
        handwriting.onStrokesChanged = { onHandwritingStrokesChanged(it) }
        handwriting.onCandidateSelected = {
            if (isHandwritingOpen) onHandwritingCandidateSelected(it) else CommitTextResult.REJECTED
        }
        handwriting.onResourcesRequested = { if (isHandwritingOpen) onHandwritingResourcesRequested() }
        handwriting.onEditAction = { if (isHandwritingOpen) onKeyboardAction(it) }
        handwriting.onFullScreenChanged = { fullScreen ->
            if (isHandwritingOpen) changePanelExpansion(if (fullScreen) PanelExpansion.FULLSCREEN else PanelExpansion.COMPACT)
        }
        secureClipboard.onItemSelected = { onSecureClipboardSelected(it) }
        shapeLookup.onChoice = { index, value, current -> if (isShapeLookupOpen) onShapeChoice(index, value, current) }
        shapeLookup.onReset = {
            if (isShapeLookupOpen) {
                // Clearing a query keeps the keyboard visible and skips the mode transition.
                if (shapeEditing) cancelPendingGestures()
                onShapeReset()
            }
        }
        privateDraft.onPreview = { if (isPrivateDraftOpen) onPrivateDraftPreview() }
        privateDraft.onEncrypt = { if (!released && isPrivateDraftOpen && !sensitive) onCipherRequested(true) }
        privateDraft.onCaretRequested = { if (isPrivateDraftOpen) dispatchKeyboardAction(it) }
        privateDraft.onFinish = { if (isPrivateDraftOpen) onPrivateDraftFinished(it) }
        secureClipboard.onCopySelectionRequested = { onCopySelectionRequested() }
        secureClipboard.onCopyConfirmationAction = { onCopyConfirmationAction() }
        secureClipboard.onCopyConfirmationCancelled = { onCopyConfirmationCancelled() }
        secureClipboard.onPasteConfirmed = { onPasteConfirmed() }
        secureClipboard.onPasteCancelled = { onPasteCancelled() }
        secureClipboard.onImportRequested = { if (isSecureClipboardOpen) onClipboardImportRequested() }
        secureClipboard.onManageRequested = {
            onUserInteraction()
            onSecureClipboardManagementRequested()
        }
        secureClipboard.onReloadRequested = {
            if (isSecureClipboardOpen) onSecureClipboardReloadRequested()
        }
        bindAiCallbacks()
    }

    private fun bindAiCallbacks() {
        ai.onSubmit = { action, input, target -> onAiSubmit(action, input, target) }
        ai.onCancel = { onAiCancel() }
        ai.onDeviceAgentDraftChanged = { onAiDeviceAgentDraftChanged(it) }
        ai.onDraftCaretRequested = { if (isAiOpen) dispatchKeyboardAction(it) }
        ai.onDeviceAgentTaskSubmitted = { onAiDeviceAgentTaskSubmitted(it) }
        ai.onInsert = { value, includeThinking, sections -> onAiInsert(value, includeThinking, sections) }
        ai.onUseDraftSelection = { source, start, end ->
            if (isAiOpen && !isAiDeviceAgentMode) onAiUseDraftSelection(source, start, end)
        }
        ai.onCandidateSelected = { index, id -> if (isAiEditing) onAiCandidateSelected(index, id) }
        ai.onCandidatePageChanged = { if (isAiEditing) onAiCandidatePageChanged(it) }
        ai.onCandidatesExpanded = { setAiCandidatesExpanded(!aiCandidatesExpanded) }
        ai.onThinkingVisibilityChanged = { onAiThinkingVisibilityChanged(it) }
        ai.onReasoningModeChanged = { onAiReasoningModeChanged(it) }
        ai.onConversationSelected = { cancelPendingGestures(); onAiConversationSelected(it) }
        ai.onConversationDeleted = { onAiConversationDeleted(it) }
        ai.onNewConversation = { cancelPendingGestures(); onAiNewConversation() }
        ai.onConversationsRequested = { onAiConversationsRequested() }
        ai.onContextAction = { onAiContextAction(it) }
        ai.onPageRequested = { onAiPageRequested() }
        ai.onPageSelected = { onAiPageSelected(it) }
        ai.onPageCancelled = { onAiPageCancelled() }
        ai.onConversationRename = { onAiConversationRename(it) }
        ai.onRenameCancelled = { onAiRenameCancelled() }
        ai.onModelSelected = { onAiModelSelected(it) }
        ai.onModelModeSelected = { onAiModelModeSelected(it) }
        ai.onLocalModelSettings = { onLocalModelSettings() }
        ai.onSettings = { onAiSettingsRequested() }
        ai.onOpenAssistant = { onAiAssistantRequested() }
        ai.onDeviceAgent = { onAiDeviceAgentRequested() }
        ai.onAddContent = { onAiAddContentRequested() }
        ai.onImportContent = { onAiImportContentRequested() }
        ai.onRemoveAttachment = { onAiRemoveAttachment(it) }
        ai.onEditingChanged = {
            if (mode == PanelMode.AI) {
                cancelPendingGestures()
                if (!it) setAiCandidatesExpanded(false)
                setPanelVisible(keyboardColumn, it && !aiCandidatesExpanded)
                if (it) {
                    keyboard.startEditor(EditorInputOptions(), restarting = true)
                    keyboard.setComposing(aiSnapshot.isComposing)
                }
                updateKeyboardLayout()
                updatePanelLayout()
                refreshHeader()
            }
        }
    }

    fun dispatchKeyboardAction(action: KeyboardAction) {
        if (released) return
        if (manualTools) { manualTools = false; refreshHeader() }
        if (isHandwritingOpen && handwriting.dispatchEdit(action)) return
        if (isShapeLookupOpen) {
            onShapeAction(action)
        } else if (isPrivateDraftOpen || isTextStegoOpen) {
            onKeyboardAction(action)
        } else if (mode == PanelMode.EMOJI && emoji.isSearchActive) {
            onSearchAction(action)
        } else if (mode == PanelMode.AI && ai.editing) {
            if (ai.isDeviceAgentMode) onAiDeviceAgentDraftChanged(action) else onAiDraftChanged(action)
        } else if (mode == PanelMode.AI) {
            onUserInteraction()
        } else {
            if (action is KeyboardAction.Text && currentLanguage == InputLanguage.CHINESE && !sensitive) {
                enginePreparation.onInputAttempt()
            }
            onKeyboardAction(action)
        }
    }

    private fun selectVisibleCandidate(index: Int) {
        val snapshot = visibleSnapshot()
        snapshot.candidates.getOrNull(index)?.let {
            if (mode == PanelMode.AI) onAiCandidateSelected(index, it.id)
            else onCandidateSelected(index, it.id)
        }
    }

    private fun toggleMode(target: PanelMode) {
        showMode(if (mode == target) PanelMode.KEYBOARD else target)
    }

    private fun requestAi() {
        // Refresh the editor policy before opening or explaining this entry.
        val revision = panelRevision
        val wasEnabled = orders.aiEnabled
        onUserInteraction()
        if (!isCurrentPanel(revision) || orders.aiEnabled != wasEnabled || !showShortcut(ToolbarAction.AI) ||
            isShapeLookupOpen || isPrivateDraftOpen || isTextStegoOpen) return
        if (!aiAvailable) {
            Toast.makeText(context, R.string.ai_entry_privacy_blocked, Toast.LENGTH_LONG).show()
            return
        }
        if (!orders.aiEnabled) return onDisabledAiRequested()
        showMode(if (mode == PanelMode.AI) PanelMode.KEYBOARD else PanelMode.AI, userInitiated = false)
    }

    private fun requestCipher() {
        if (!released && mode == PanelMode.KEYBOARD && !sensitive && editorOptions.layout == EditorLayout.TEXT &&
            toolbar.isVisible) onCipherRequested(false)
    }

    private fun showMode(target: PanelMode, userInitiated: Boolean = true, cipher: Boolean = false) {
        if (released || target == PanelMode.AI && !canOpenAi) return
        val revision = ++panelRevision
        val shapeChanged = isShapeLookupOpen != (target == PanelMode.SHAPE_LOOKUP)
        val candidatesChanged = (mode == PanelMode.CANDIDATES) != (target == PanelMode.CANDIDATES)
        val privateChanged = isPrivateDraftOpen != (target == PanelMode.PRIVATE_DRAFT)
        val stegoChanged = isTextStegoOpen != (target == PanelMode.TEXT_STEGO)
        val aiChanged = (mode == PanelMode.AI) != (target == PanelMode.AI)
        val handwritingChanged = (mode == PanelMode.HANDWRITING) != (target == PanelMode.HANDWRITING)
        val leavingSearch = mode == PanelMode.EMOJI && emoji.isSearchActive && target != PanelMode.EMOJI
        if (mode != target) {
            cancelPendingGestures()
            if (!isCurrentPanel(revision)) return
            if (userInitiated) onUserInteraction()
            if (!isCurrentPanel(revision) || target == PanelMode.AI && !canOpenAi) return
            manualTools = false
            panelExpansion = PanelExpansion.COMPACT
            handwriting.setFullScreen(false)
            onPanelExpansionChanged()
            if (!isCurrentPanel(revision)) return
        }
        if (leavingSearch) emoji.endSearch()
        if (!isCurrentPanel(revision)) return
        mode = target
        if (stegoChanged) {
            stegoReadOnly = false
            if (isCipherOpen) cipherPanel.clear()
            isCipherOpen = cipher
        }
        if (privateChanged || stegoChanged) candidateStrip.setPrivateDraftMode(isPrivateDraftOpen || isTextStegoOpen)
        if (isPrivateDraftOpen || isTextStegoOpen) {
            keyboard.startEditor(EditorInputOptions())
            keyboard.setComposing(false)
            candidateStrip.render(EngineSnapshot.Empty)
        } else if (isShapeLookupOpen) {
            shapeEditing = true
            keyboard.startEditor(EditorInputOptions(), shapeQuery = true)
            keyboard.setLanguage(InputLanguage.ENGLISH)
            keyboard.setComposing(false)
        } else if (target != PanelMode.AI && !isSearchEditing) {
            renderEditorLanguage()
        }
        if (shapeChanged && !isShapeLookupOpen) {
            shapeLookup.render("", null, emptyList(), loading = false, failed = false)
            keyboard.startEditor(editorOptions)
        }
        if (privateChanged && !isPrivateDraftOpen) {
            privateSnapshot = EngineSnapshot.Empty
            privateDraft.render("", hasInput = false, busy = false, showFull = false)
            if (!isTextStegoOpen) {
                keyboard.startEditor(editorOptions)
                candidateStrip.render(currentSnapshot)
            }
        }
        if (stegoChanged && !isTextStegoOpen) {
            stegoSnapshot = EngineSnapshot.Empty
            textStegoPanel.clear()
            keyboard.startEditor(editorOptions)
            candidateStrip.render(currentSnapshot)
        }
        if (privateChanged) updatePrivateDraftLabel()
        if ((privateChanged || stegoChanged) && android.os.Build.VERSION.SDK_INT >= 34) {
            candidateStrip.setAccessibilityDataSensitive(if (isPrivateDraftOpen || isTextStegoOpen) View.ACCESSIBILITY_DATA_SENSITIVE_YES
                else View.ACCESSIBILITY_DATA_SENSITIVE_AUTO)
        }
        if (handwritingChanged) {
            handwriting.clear()
            if (!isCurrentPanel(revision)) return
            if (!isHandwritingOpen) onHandwritingVisibilityChanged(false)
            if (!isCurrentPanel(revision)) return
        }
        if (aiChanged) {
            onAiVisibilityChanged(target == PanelMode.AI)
            if (!isCurrentPanel(revision)) return
            if (target == PanelMode.AI) ai.setEditing(true)
            else {
                ai.reset()
                aiSnapshot = EngineSnapshot.Empty
                aiCandidatesExpanded = false
                candidateStrip.render(currentSnapshot)
                keyboard.startEditor(editorOptions)
            }
        }
        restorePanelComposition(target, leavingSearch)
        updateKeyboardLayout()
        renderPanelVisibility(target)
        if (target == PanelMode.AI && aiChanged) onAiConversationsRequested()
        if (!isCurrentPanel(revision)) return
        updatePanelLayout()
        refreshHeader()
        if (shapeChanged) onShapeVisibilityChanged(isShapeLookupOpen)
        if (privateChanged && isCurrentPanel(revision)) onPrivateDraftVisibilityChanged(isPrivateDraftOpen)
        if (stegoChanged && isCurrentPanel(revision)) onTextStegoVisibilityChanged(isTextStegoOpen)
        // Finishing the previous composition can synchronously replace this keyboard.
        if (handwritingChanged && isCurrentPanel(revision) && isHandwritingOpen) onHandwritingVisibilityChanged(true)
        if (candidatesChanged && isCurrentPanel(revision)) onCandidatesExpandedChanged(target == PanelMode.CANDIDATES)
    }

    private fun restorePanelComposition(target: PanelMode, leavingSearch: Boolean) {
        if (leavingSearch && target != PanelMode.AI && !isShapeLookupOpen && !isPrivateDraftOpen && !isTextStegoOpen) {
            keyboard.startEditor(editorOptions)
        }
        if (target == PanelMode.EMOJI && emoji.isSearchActive) keyboard.startEditor(EditorInputOptions())
        // startEditor resets preedit, including when only the visible draft changed.
        keyboard.setComposing(!isShapeLookupOpen && visibleSnapshot().isComposing)
    }

    private fun renderPanelVisibility(target: PanelMode) {
        returnButton.visibility = if (target == PanelMode.KEYBOARD) View.GONE else View.VISIBLE
        setPanelVisible(expandedCandidates, target == PanelMode.CANDIDATES)
        candidateStrip.setExpanded(target == PanelMode.CANDIDATES)
        if (target == PanelMode.CANDIDATES) expandedCandidates.render(currentSnapshot)
        else expandedCandidates.clear()
        secureClipboard.setPanelVisible(target == PanelMode.SECURE_CLIPBOARD)
        setPanelVisible(shapeLookup, isShapeLookupOpen)
        setPanelVisible(privateDraft, isPrivateDraftOpen)
        setPanelVisible(textStegoPanel.choices, isTextStegoOpen && !isCipherOpen)
        setPanelVisible(textStegoPanel, isTextStegoOpen && !isCipherOpen)
        if (isCipherOpen || cipherForm.isInitialized()) {
            setPanelVisible(cipherPanel.choices, isCipherOpen)
            setPanelVisible(cipherPanel, isCipherOpen)
        }
        setPanelVisible(ai, target == PanelMode.AI && canOpenAi)
        setPanelVisible(emoji, target == PanelMode.EMOJI)
        setPanelVisible(handwriting, target == PanelMode.HANDWRITING)
        setPanelVisible(
            keyboardColumn,
            target == PanelMode.KEYBOARD || emoji.isSearchActive && target == PanelMode.EMOJI ||
                target == PanelMode.AI && ai.editing || isShapeLookupOpen && shapeEditing || isPrivateDraftOpen || isStegoEditing,
        )
    }

    private fun setAiCandidatesExpanded(expanded: Boolean) {
        if (mode != PanelMode.AI) return
        aiCandidatesExpanded = expanded && aiSnapshot.candidates.isNotEmpty()
        ai.setCandidatesExpanded(aiCandidatesExpanded)
        setPanelVisible(expandedCandidates, aiCandidatesExpanded)
        setPanelVisible(ai, !aiCandidatesExpanded)
        setPanelVisible(keyboardColumn, !aiCandidatesExpanded && ai.editing)
        if (aiCandidatesExpanded) expandedCandidates.render(aiSnapshot) else expandedCandidates.clear()
        updatePanelLayout()
        refreshHeader()
    }

    private fun setSearchCandidatesExpanded(expanded: Boolean) {
        if (!isSearchEditing) return
        val showCandidates = expanded && searchSnapshot.candidates.isNotEmpty()
        if (showCandidates && !searchCandidatesExpanded) cancelPendingGestures()
        searchCandidatesExpanded = showCandidates
        candidateStrip.setExpanded(searchCandidatesExpanded)
        setPanelVisible(expandedCandidates, searchCandidatesExpanded)
        setPanelVisible(emoji, !searchCandidatesExpanded)
        setPanelVisible(keyboardColumn, !searchCandidatesExpanded)
        if (searchCandidatesExpanded) expandedCandidates.render(searchSnapshot) else expandedCandidates.clear()
        updatePanelLayout()
        refreshHeader()
    }

    private fun visibleSnapshot(): EngineSnapshot = when {
        mode == PanelMode.AI -> aiSnapshot
        isPrivateDraftOpen -> privateSnapshot
        isTextStegoOpen -> stegoSnapshot
        isSearchEditing -> searchSnapshot
        else -> currentSnapshot
    }

    private fun changePanelExpansion(value: PanelExpansion) {
        val revision = panelRevision
        onUserInteraction()
        if (!isCurrentPanel(revision)) return
        cancelPendingGestures()
        if (!isCurrentPanel(revision)) return
        panelExpansion = value
        onPanelExpansionChanged()
        if (!isCurrentPanel(revision)) return
        handwriting.setFullScreen(value == PanelExpansion.FULLSCREEN)
        updatePanelLayout()
        refreshHeader()
        requestLayout()
    }

    private fun updateHeaderMargin(view: View, margin: Int) {
        val params = view.layoutParams as FrameLayout.LayoutParams
        if (params.marginEnd != margin) { params.marginEnd = margin; view.layoutParams = params }
    }

    private fun arrangeToolbar(contentWidth: Int) {
        val params = toolbar.layoutParams as FrameLayout.LayoutParams
        val available = contentWidth - params.marginStart - params.marginEnd
        // The scroll row itself can be wider than its viewport. Count only visible shortcuts
        // through the tools button, accounting for the fixed controls on both ends.
        var required = 0
        for (action in orders.standard) {
            val button = toolbarButtons.getValue(action)
            if (button.isVisible) required += button.layoutParams.width
            if (button === toolsButton) break
        }
        val order = when {
            manualTools -> orders.expanded
            toolsButton.isVisible && contentWidth > 0 && required > available -> orders.compact
            else -> orders.standard
        }
        if (toolbarOrder === order) return
        toolbarOrder = order
        toolbar.cancelPendingInputEvents()
        if (manualTools) toolbarRow.bringChildToFront(retryButton)
        for (action in order) {
            toolbarRow.bringChildToFront(toolbarButtons.getValue(action))
            if (action == ToolbarAction.HANDWRITING) {
                toolbarRow.bringChildToFront(reconvertButton)
                toolbarRow.bringChildToFront(undoCandidateButton)
                if (!manualTools) toolbarRow.bringChildToFront(retryButton)
            }
        }
        toolbar.scrollTo(0, 0)
    }

    private fun showShortcut(action: ToolbarAction) = manualTools || action !in orders.layout.hidden

    private fun refreshHeader() {
        backNavigation.refresh()
        val snapshot = visibleSnapshot()
        val state = HeaderState(mode, isPanelExpanded, manualTools, aiAvailable, canReconvert,
            snapshot.canUndoSelection, snapshot.selection != null && snapshot.canSelectSyllable,
            snapshot.isComposing || snapshot.candidates.isNotEmpty(), engineStatus, currentLanguage,
            currentPack != null, sensitive, capabilities, editorOptions.layout, ai.editing, isSearchEditing,
            glideSuggestionsActive, canNavigateBack, commitRecovery.hasPendingEdit)
        if (renderedHeader == state) return
        renderedHeader = state
        expansionButton.visibility = if (mode == PanelMode.KEYBOARD || isPrivateDraftOpen) GONE else VISIBLE
        expansionButton.setImageResource(if (mode == PanelMode.CANDIDATES) R.drawable.ic_handwriting_fullscreen else R.drawable.ic_panel_expand)
        expansionButton.rotation = if (isPanelExpanded) 180f else 0f
        expansionButton.setActionLabel(if (isPanelExpanded) R.string.panel_collapse else R.string.panel_expand)
        val recoveringCommit = mode == PanelMode.KEYBOARD && state.pendingCommit
        hideKeyboardButton.isVisible = !recoveringCommit && (mode == PanelMode.KEYBOARD || isPrivateDraftOpen)
        val reservedEnd = dp(48)
        updateHeaderMargin(toolbar, reservedEnd)
        if (candidateStrip.parent === header) updateHeaderMargin(candidateStrip, reservedEnd)
        updateHeaderMargin(glideSuggestions, reservedEnd)
        aiButton.renderAiEntryAvailability(aiAvailable, orders.aiEnabled)
        reconvertButton.visibility = if (manualTools && canReconvert && mode == PanelMode.KEYBOARD) VISIBLE else GONE
        candidateStrip.renderReconversion(canReconvert && mode == PanelMode.KEYBOARD)
        val visibleSnapshot = visibleSnapshot()
        undoCandidateButton.visibility = if (manualTools && visibleSnapshot.canUndoSelection) VISIBLE else GONE
        keyboard.setSyllableSelection(visibleSnapshot.selection != null && visibleSnapshot.canSelectSyllable)
        val hasCandidates = visibleSnapshot.isComposing || visibleSnapshot.candidates.isNotEmpty()
        // Keep the idle entry discoverable without reducing the four-candidate
        // capacity of a compact composing row.
        candidateStrip.renderAiEntry(aiAvailable, enabled = orders.aiEnabled, visible =
            showShortcut(ToolbarAction.AI) && mode != PanelMode.AI && !hasCandidates && !isPrivateDraftOpen && !isTextStegoOpen)
        val needsStatus = engineStatus == InputEngineStatus.PENDING_CONFIGURATION ||
            engineStatus == InputEngineStatus.FAILED
        // Explicit tool navigation takes priority over candidate refreshes.
        val showCandidates = !recoveringCommit && !manualTools && when (mode) {
            PanelMode.AI -> false
            PanelMode.KEYBOARD, PanelMode.CANDIDATES -> hasCandidates || needsStatus
            PanelMode.EMOJI -> isSearchEditing && hasCandidates
            PanelMode.PRIVATE_DRAFT, PanelMode.TEXT_STEGO -> hasCandidates
            PanelMode.SECURE_CLIPBOARD, PanelMode.HANDWRITING, PanelMode.SHAPE_LOOKUP -> false
        }
        candidateStrip.visibility = if (showCandidates) VISIBLE else GONE
        toolbar.isVisible = !recoveringCommit && (!showCandidates || candidateStrip.parent !== header)
        glideSuggestions.isVisible = !recoveringCommit && glideSuggestionsActive && mode == PanelMode.KEYBOARD && !manualTools
        if (glideSuggestions.isVisible) { candidateStrip.visibility = GONE; toolbar.visibility = GONE }
        commitRecovery.isVisible = recoveringCommit
        applyHeaderHeight()
        returnButton.visibility = if (toolbar.isVisible && canNavigateBack && !isPrivateDraftOpen) VISIBLE else GONE
        val toolbarParams = toolbar.layoutParams as FrameLayout.LayoutParams
        val start = if (returnButton.isVisible) dp(48) else 0
        if (toolbarParams.marginStart != start) { toolbarParams.marginStart = start; toolbar.layoutParams = toolbarParams }
        refreshShortcuts()
        updateSpaceDictation()
        arrangeToolbar(width - paddingLeft - paddingRight)
    }

    private fun refreshShortcuts() {
        val ordinary = mode == PanelMode.KEYBOARD
        val text = editorOptions.layout == EditorLayout.TEXT
        val allowDraft = ordinary && !sensitive && text
        val navigation = !isShapeLookupOpen && !isPrivateDraftOpen && !isTextStegoOpen
        toolsButton.isVisible = !manualTools && navigation
        retryButton.isVisible = manualTools && engineStatus == InputEngineStatus.FAILED &&
            (ordinary || mode == PanelMode.CANDIDATES || isSearchEditing)
        updateCopySelectionButton()
        aiButton.isVisible = navigation && showShortcut(ToolbarAction.AI)
        emojiButton.isVisible = navigation && showShortcut(ToolbarAction.EMOJI)
        stegoButton.isVisible = allowDraft && showShortcut(ToolbarAction.STEGO)
        cipherButton.isVisible = allowDraft && showShortcut(ToolbarAction.CIPHER)
        // More only needs a second route to shape lookup when it is hidden on the primary row.
        shapeButton.isVisible = allowDraft && (manualTools == (ToolbarAction.SHAPE in orders.layout.hidden))
        privateDraftButton.isVisible = isPrivateDraftOpen || allowDraft && showShortcut(ToolbarAction.PRIVATE_DRAFT)
        secureClipboardButton.isVisible = !sensitive && (ordinary || manualTools) && showShortcut(ToolbarAction.VAULT)
        numbersButton.isVisible = ordinary && text && showShortcut(ToolbarAction.NUMBERS)
        val shortcuts = ordinary || manualTools
        toolbarButtons.getValue(ToolbarAction.HANDWRITING).isVisible = shortcuts && showShortcut(ToolbarAction.HANDWRITING)
        toolbarButtons.getValue(ToolbarAction.PLACEMENT).isVisible = shortcuts && showShortcut(ToolbarAction.PLACEMENT)
        toolbarButtons.getValue(ToolbarAction.SETTINGS).isVisible = shortcuts && showShortcut(ToolbarAction.SETTINGS)
        languageButton.isVisible = shortcuts && (!isAiOpen || isAiEditing) && showShortcut(ToolbarAction.LANGUAGE)
        val chineseTools = shortcuts && mode != PanelMode.AI && !isSearchEditing &&
            currentLanguage == InputLanguage.CHINESE && currentPack == null && !sensitive && text
        fuzzyButton.isVisible = chineseTools && ordinary && showShortcut(ToolbarAction.FUZZY) &&
            EngineCapability.FUZZY_PINYIN in capabilities
        scriptButton.isVisible = chineseTools && showShortcut(ToolbarAction.SCRIPT) &&
            EngineCapability.CHINESE_SCRIPT in capabilities
        layoutButton.isVisible = chineseTools && ordinary && showShortcut(ToolbarAction.LAYOUT) &&
            EngineCapability.NINE_KEY_PINYIN in capabilities
    }

    private fun setPanelVisible(panel: View, visible: Boolean) {
        panel.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun updateEmojiSearchLayout(searchActive: Boolean) {
        if (mode != PanelMode.EMOJI) return
        setPanelVisible(keyboardColumn, searchActive)
        setPanelVisible(expandedCandidates, false)
        setPanelVisible(emoji, true)
        candidateStrip.setExpanded(false)
        candidateStrip.render(if (searchActive) searchSnapshot else currentSnapshot)
        keyboard.startEditor(if (searchActive) EditorInputOptions() else editorOptions)
        if (searchActive) {
            keyboard.setKeyboardLayout(ChineseKeyboardLayout.FULL)
            keyboard.setDoublePinyinScheme(DoublePinyinScheme.OFF)
            // Reserve room for both results and all key rows on entering search.
            panelExpansion = PanelExpansion.EXPANDED
            onPanelExpansionChanged()
        } else {
            renderEditorLanguage()
            keyboard.setComposing(currentSnapshot.isComposing)
        }
        updatePanelLayout()
    }

    private fun updatePanelLayout() {
        val aiEditing = mode == PanelMode.AI && ai.editing && !aiCandidatesExpanded
        val searchActive = isSearchEditing && !searchCandidatesExpanded
        val shapeTyping = isShapeLookupOpen && shapeEditing
        val work = layoutWorkPanelInput(aiEditing)
        val editing = searchActive || shapeTyping || isStegoEditing || work != null
        val split = editing && viewportPlan.splitDetailPanel
        // AI keeps three primary commands visible; reserve their width in a short landscape window.
        val detailWeight = if (aiEditing) 5f * resources.configuration.fontScale.coerceIn(1f, 1.5f) else 1f
        val keyboardWeight = if (aiEditing) 7f else 2f
        val compactPanel = dp(if (viewportPlan.candidateInline) EMOJI_SEARCH_HEIGHT_DP else PANEL_HEIGHT_DP)
        val compactWork = workPanelDensity == WorkPanelDensity.COMPACT
        val defaultHeight = work?.preferredHeight(split) ?: when {
            editing && !split -> keyboard.preferredHeight + dp(when {
                shapeTyping -> 192
                isTextStegoOpen -> if (compactWork) 256 else 320
                else -> 224
            })
            isTextStegoOpen && stegoReadOnly -> dp(if (compactWork) 256 else 320)
            mode == PanelMode.CANDIDATES || aiCandidatesExpanded || searchCandidatesExpanded -> keyboard.preferredHeight
            mode == PanelMode.AI && !editing -> dp(if (compactWork) 300 else 360)
            else -> compactPanel
        }
        val viewport = availablePanelHeight.takeIf { it > 0 } ?: naturalViewportHeight()
        val extra = if (isWorkPanelOpen && !aiCandidatesExpanded) dp(if (compactWork) 48 else 64) else 0
        val body = PanelSizePolicy.bodyHeight(panelExpansion, viewport, panelChromeHeight, defaultHeight, extra)
        val workHeights = work?.fit(body, split)
        val stackedLookup = isLookupTyping && !split
        val detailHeight = workHeights?.detail ?: if (stackedLookup)
            PanelSizePolicy.lookupHeight(body, keyboard.preferredHeight, dp(PanelSizePolicy.LOOKUP_ROW_DP)) else body
        content.orientation = if (split) HORIZONTAL else VERTICAL
        fun sizeDetail(view: View, active: Boolean, weight: Float) {
            if (split && active) {
                val height = when (view) {
                    privateDraft -> minOf(body, dp(if (body >= dp(144)) 144 else 48))
                    ai -> minOf(body, dp(ai.keyboardControlsHeightDp))
                    else -> body
                }
                sizePanel(view, height, width = 0, weight = weight, gravity = if (work == null) -1 else Gravity.BOTTOM,
                    endMargin = if (work == null) 0 else dp(4))
            } else sizePanel(view, if (active) detailHeight else body)
        }
        sizeDetail(emoji, searchActive, 1f)
        sizeDetail(shapeLookup, shapeTyping, 2f)
        sizeDetail(privateDraft, isPrivateDraftOpen, 2f)
        sizeDetail(if (isCipherOpen) cipherPanel else textStegoPanel, isStegoEditing, 2f)
        sizeDetail(ai, aiEditing, detailWeight)
        privateDraft.setSideBySideLayout(split && body >= dp(144))
        sizePanel(workInput, workHeights?.input ?: 0)
        val keyHeight = workHeights?.keys ?: if (stackedLookup) body - detailHeight else LayoutParams.WRAP_CONTENT
        sizePanel(keyboardContainer, keyHeight)
        sizePanel(readings, if (work != null) LayoutParams.MATCH_PARENT else keyboard.preferredHeight, width = dp(60))
        sizePanel(keyboardColumn, LayoutParams.WRAP_CONTENT, if (split) 0 else LayoutParams.MATCH_PARENT,
            if (split) keyboardWeight else 0f, if (split && work != null) Gravity.BOTTOM else -1)
        sizePanel(secureClipboard, body)
        sizePanel(handwriting, body)
        sizePanel(expandedCandidates, body)
    }

    private fun layoutWorkPanelInput(aiEditing: Boolean): WorkPanelSize? {
        val stegoEditing = isStegoEditing
        val localDraft = isPrivateDraftOpen || stegoEditing
        val candidateHost = if (localDraft) workInput.candidates else header
        if (candidateStrip.parent !== candidateHost) {
            (candidateStrip.parent as? ViewGroup)?.removeView(candidateStrip)
            if (localDraft) candidateHost.addView(candidateStrip, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
            else header.addView(candidateStrip, header.indexOfChild(glideSuggestions),
                FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { marginEnd = dp(48) })
        }
        candidateStrip.applyViewport(viewportPlan, inline = localDraft || viewportPlan.candidateInline)
        ai.setKeyboardInputHost(if (aiEditing) workInput else null)
        setPanelVisible(privateDraft.inputRow, isPrivateDraftOpen)
        setPanelVisible(workInput.draft, !stegoEditing)
        setPanelVisible(workInput, localDraft || aiEditing)
        if (!workInput.isVisible) return null
        val compact = workPanelDensity == WorkPanelDensity.COMPACT
        val detail = when {
            isPrivateDraftOpen -> 48
            stegoEditing -> StegoPanelView.editingHeightDp(compact)
            else -> ai.keyboardControlsHeightDp
        }
        val minimumDetail = when {
            isPrivateDraftOpen || ai.isDeviceAgentMode -> 48
            stegoEditing -> 144
            else -> 96
        }
        val draftHeight = if (stegoEditing) 0 else dp(if (compact) 48 else 72)
        val candidateHeight = dp(48) + if (stegoEditing) workInput.dividerHeight else 0
        return WorkPanelSize(dp(detail), dp(minimumDetail), draftHeight, candidateHeight, keyboard.preferredHeight)
    }

    private fun sizePanel(
        view: View, height: Int, width: Int = LayoutParams.MATCH_PARENT, weight: Float = 0f,
        gravity: Int = -1, endMargin: Int = 0,
    ) {
        val params = view.layoutParams as LayoutParams
        if (params.height == height && params.width == width && params.weight == weight &&
            params.gravity == gravity && params.marginEnd == endMargin) return
        params.height = height
        params.width = width
        params.weight = weight
        params.gravity = gravity
        params.marginEnd = endMargin
        view.layoutParams = params
    }

    private val isLookupTyping get() = isSearchEditing && !searchCandidatesExpanded || isShapeLookupOpen && shapeEditing

    private fun isDetailEditing(): Boolean =
        isLookupTyping || (mode == PanelMode.AI && ai.editing && !aiCandidatesExpanded) || isPrivateDraftOpen || isStegoEditing

    private fun applyViewportPlan(plan: KeyboardViewportPlan) {
        if (viewportPlan == plan) return
        viewportPlan = plan
        commitRecovery.setInline(plan.candidateInline)
        applyHeaderHeight()
        keyboard.setViewportLayout(plan.compactKeyboard, plan.landscapeKeyboard)
        updatePanelLayout()
    }

    private val isWorkPanelOpen get() = isPrivateDraftOpen || isTextStegoOpen || isAiOpen

    private fun applyHeaderHeight() {
        // Candidate arrival and tool navigation must not move the key rows.
        // Only an actual viewport change may select the compact header budget.
        val heightPx = dp(if (isWorkPanelOpen) KeyboardViewportPolicy.INLINE_HEADER_HEIGHT_DP else viewportPlan.headerHeightDp)
        val params = header.layoutParams
        if (params.height != heightPx) {
            params.height = heightPx
            header.layoutParams = params
        }
    }

    private fun naturalViewportHeight(): Int = maxOf(
        keyboard.preferredHeight + dp(KeyboardViewportPolicy.STACKED_HEADER_HEIGHT_DP),
        dp(NATURAL_VIEWPORT_HEIGHT_DP),
    )

    private fun toolbarButton(label: String, description: String, action: () -> Unit) = PanelButton(context).apply {
        text = label
        contentDescription = description
        textSize = if (label.length > 1) 15f else 20f
        setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurface, Color.BLACK))
        letterSpacing = 0f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        insetTop = 0
        insetBottom = 0
        setPadding(0, 0, 0, 0)
        setSingleLine()
        setBackgroundColor(Color.TRANSPARENT)
        elevation = 0f
        stateListAnimator = null
        layoutParams = LayoutParams(dp(48), dp(48))
        setOnClickListener { action() }
        setOnLongClickListener {
            Toast.makeText(context, contentDescription, Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun resolveColor(attribute: Int, fallback: Int): Int {
        val values = context.obtainStyledAttributes(intArrayOf(attribute))
        return values.getColor(0, fallback).also { values.recycle() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun invalidateRenderCaches() {
        renderedHeader = null
        renderedChineseOptions = null
        lastChineseOptions?.let(::renderChineseOptions)
    }

    private data class HeaderState(
        val mode: PanelMode,
        val expanded: Boolean,
        val manualTools: Boolean,
        val aiAvailable: Boolean,
        val canReconvert: Boolean,
        val canUndo: Boolean,
        val canSelectSyllable: Boolean,
        val hasCandidates: Boolean,
        val engineStatus: InputEngineStatus,
        val language: InputLanguage,
        val languagePack: Boolean,
        val sensitive: Boolean,
        val capabilities: Set<EngineCapability>,
        val layout: EditorLayout,
        val aiEditing: Boolean,
        val searchEditing: Boolean,
        val glideSuggestions: Boolean,
        val canNavigateBack: Boolean,
        val pendingCommit: Boolean,
    )

    private enum class PanelMode {
        KEYBOARD,
        EMOJI,
        SECURE_CLIPBOARD,
        AI,
        HANDWRITING,
        SHAPE_LOOKUP,
        PRIVATE_DRAFT,
        TEXT_STEGO,
        CANDIDATES,
    }

    private companion object {
        const val PANEL_HEIGHT_DP = 260
        const val EMOJI_SEARCH_HEIGHT_DP = 224
        const val NATURAL_VIEWPORT_HEIGHT_DP = 420
    }
}
