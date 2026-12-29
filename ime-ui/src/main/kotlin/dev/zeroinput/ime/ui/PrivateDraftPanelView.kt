package dev.zeroinput.ime.ui

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

enum class PrivateDraftAction { SAVE_AND_CLOSE, SAVE_AND_SUBMIT, SUBMIT_ONLY }

internal class PrivateDraftPanelView(context: Context) : LinearLayout(context) {
    var onPreview: () -> Unit = {}
    var onEncrypt: () -> Unit = {}
    var onFinish: (PrivateDraftAction) -> Unit = {}
    var onCaretRequested: (KeyboardAction.MoveDraftCaret) -> Unit = {}
    var isSaving = false
        private set
    private var caret: DraftCaretUi? = null
    fun renderCaret(value: DraftCaretUi) { caret = value }

    private val draft = DraftTextView(context).apply {
        styleWorkPanelInput()
        setHint(R.string.private_draft_hint)
        isClickable = true
        onCaretRequested = { this@PrivateDraftPanelView.onCaretRequested(it) }
        minHeight = dp(48)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), 0, dp(8), 0)
        isSaveEnabled = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val draftScroll = ScrollView(context).apply {
        background = workPanelFieldBackground(true)
        isSaveEnabled = false
        isFillViewport = true
        addView(draft, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val scrollToDraftCaret = Runnable {
        val offset = caret?.offset ?: draft.text.length
        if (offset in 0..draft.text.length) draft.bringPointIntoView(offset)
    }
    private var fullVisible = false
    private val preview = command(R.string.private_draft_preview) { onPreview() }.apply {
        minWidth = dp(48)
        maxWidth = dp(100)
    }
    private val encrypt = command(R.string.private_draft_encrypt) { if (!isSaving) onEncrypt() }.apply {
        minWidth = dp(48)
        maxWidth = dp(76)
    }
    private val save = command(R.string.private_draft_save_close) { onFinish(PrivateDraftAction.SAVE_AND_CLOSE) }
    private val submit = command(R.string.private_draft_save_submit) { onFinish(PrivateDraftAction.SAVE_AND_SUBMIT) }
    private val submitOnly = command(R.string.private_draft_submit_only) { onFinish(PrivateDraftAction.SUBMIT_ONLY) }
    private val commands = listOf(save, submit, submitOnly)
    private val blankNotice = TextView(context).apply {
        setText(R.string.private_draft_blank)
        gravity = Gravity.CENTER
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val inputRow = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        addView(draftScroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(preview, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
        addView(encrypt, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply { marginStart = dp(4) })
    }

    init {
        isSaveFromParentEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        isBaselineAligned = false
        gravity = Gravity.BOTTOM
        commands.forEach { addView(it, commandLayout(sideBySide = false)) }
        addView(blankNotice, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        render("", hasInput = false, busy = false, showFull = false)
    }

    fun setSideBySideLayout(sideBySide: Boolean) {
        val direction = if (sideBySide) VERTICAL else HORIZONTAL
        if (orientation == direction) return
        orientation = direction
        gravity = if (sideBySide) Gravity.CENTER_VERTICAL else Gravity.BOTTOM
        commands.forEach { it.layoutParams = commandLayout(sideBySide) }
    }

    private fun commandLayout(sideBySide: Boolean) =
        (if (sideBySide) LayoutParams(LayoutParams.MATCH_PARENT, dp(48)) else LayoutParams(0, dp(48), 1f)).apply {
            marginStart = dp(2)
            marginEnd = dp(2)
        }

    fun render(value: String, hasInput: Boolean, busy: Boolean, showFull: Boolean,
               canFinish: Boolean = hasInput, saveOnSubmit: Boolean = true) {
        isSaving = busy
        preview.setText(if (showFull) R.string.private_draft_mask else R.string.private_draft_preview)
        preview.isEnabled = !busy
        encrypt.isEnabled = !busy
        val blank = !busy && hasInput && !canFinish
        blankNotice.visibility = if (blank) VISIBLE else GONE
        commands.forEach { button ->
            val visible = !blank && (button !== submit || saveOnSubmit)
            val enabled = visible && !busy && canFinish
            if (!enabled && button.isEnabled) button.cancelPendingInputEvents()
            button.isEnabled = enabled
            button.visibility = if (visible) VISIBLE else GONE
        }
        val showBody = showFull && !busy
        val label = if (busy) context.getString(R.string.private_draft_saving) else value
        if (showBody != fullVisible || draft.text.toString() != label) {
            fullVisible = showBody
            draft.setSingleLine(!showBody)
            draft.ellipsize = if (showBody) null else TextUtils.TruncateAt.START
            draftScroll.isVerticalScrollBarEnabled = showBody
            draft.text = label
        }
        draft.renderCaret(if (busy || !hasInput) null else caret)
        draftScroll.removeCallbacks(scrollToDraftCaret)
        if (showBody) draftScroll.post(scrollToDraftCaret) else draftScroll.scrollTo(0, 0)
    }

    fun cancelPendingGestures() {
        // The draft, preview and encryption controls live above the keyboard.
        inputRow.cancelPendingInputEvents()
        cancelPendingInputEvents()
    }

    override fun onDetachedFromWindow() {
        caret = null
        render("", hasInput = false, busy = false, showFull = false)
        super.onDetachedFromWindow()
    }

    private fun command(label: Int, action: () -> Unit) =
        PanelButton(context, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            setText(label)
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            styleWorkPanelCommand()
            setPadding(dp(2), 0, dp(2), 0)
            maxLines = 2
            filterTouchesWhenObscured = true
            setOnClickListener { if (isEnabled && visibility == VISIBLE) action() }
        }

    private fun dp(value: Int): Int = (resources.displayMetrics.density * value).toInt()
}
