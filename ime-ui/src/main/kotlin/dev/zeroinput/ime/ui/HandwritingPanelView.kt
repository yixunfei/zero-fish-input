package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import dev.zeroinput.ime.core.CommitTextResult

/** Single-character writing surface and explicit edit/commit controls. */
internal class HandwritingPanelView(context: Context) : LinearLayout(context) {
    var onStrokesChanged: (List<FloatArray>) -> Unit = {}
    var onCandidateSelected: (String) -> CommitTextResult = { CommitTextResult.REJECTED }
    var onEditAction: (KeyboardAction) -> Unit = {}
    var onFullScreenChanged: (Boolean) -> Unit = {}
    var onResourcesRequested: () -> Unit = {}
    private val canvas = HandwritingCanvasView(context).apply { onChanged = { strokes ->
        renderCandidates(emptyList())
        onStrokesChanged(strokes)
    } }
    private val candidateRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val candidateScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(candidateRow)
    }
    private var resourceUnavailable = false
    private val failureMessage = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 13f
        setPadding(dp(4), 0, dp(4), 0)
        includeFontPadding = false
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val failureAction = button(R.string.handwriting_retry) {
        if (resourceUnavailable) onResourcesRequested() else canvas.retry()
    }.apply {
        includeFontPadding = false
        insetTop = 0
        insetBottom = 0
    }
    private val failureRow = LinearLayout(context).apply {
        isBaselineAligned = false
        visibility = GONE
        addView(failureMessage, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(failureAction, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }
    private var candidates: List<String> = emptyList()
    private var rowRevision = 0L
    private var dispatchingButton = false
    var revision = 0L
        private set
    val hasStrokes: Boolean get() = canvas.hasStrokes()
    private var fullScreen = false
    private lateinit var fullScreenButton: MaterialButton
    private val editControls = controls()

    init {
        orientation = VERTICAL
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        addView(FrameLayout(context).apply {
            addView(candidateScroll, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(failureRow, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        addView(canvas, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(editControls, LayoutParams(LayoutParams.MATCH_PARENT, dp(52)))
        renderCandidates(emptyList())
    }

    private fun controls(): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(button(R.string.handwriting_undo) { canvas.undo() }, weighted())
        addView(button(R.string.handwriting_clear) { canvas.clear() }, weighted())
        addView(button(R.string.handwriting_delete) { edit(KeyboardAction.Backspace) }, weighted())
        addView(button(R.string.handwriting_space) { edit(KeyboardAction.Space) }, weighted())
        addView(button(R.string.handwriting_enter) { edit(KeyboardAction.Enter) }, weighted())
        fullScreenButton = button(R.string.handwriting_fullscreen) {
            onFullScreenChanged(!fullScreen)
        }
        fullScreenButton.text = ""
        fullScreenButton.setIconResource(R.drawable.ic_handwriting_fullscreen)
        fullScreenButton.iconSize = dp(24)
        fullScreenButton.iconPadding = 0
        fullScreenButton.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        addView(fullScreenButton, weighted())
    }

    private fun weighted() = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)

    private fun button(label: Int, action: () -> Unit) = PanelButton(context).apply {
        text = context.getString(label)
        contentDescription = text
        textSize = 13f
        letterSpacing = 0f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        setPadding(0, 0, 0, 0)
        setOnClickListener { dispatch(action) }
    }

    private inline fun dispatch(action: () -> Unit) {
        // An editor callback can synchronously activate another control on this panel.
        if (dispatchingButton) return
        dispatchingButton = true
        try { action() } finally { dispatchingButton = false }
    }

    fun dispatchEdit(action: KeyboardAction): Boolean {
        if (action != KeyboardAction.Backspace && action != KeyboardAction.Space && action != KeyboardAction.Enter) return false
        dispatch { edit(action) }
        return true
    }

    private fun edit(action: KeyboardAction) {
        if (action == KeyboardAction.Backspace) {
            if (!canvas.undo()) onEditAction(action)
            return
        }
        val first = candidates.firstOrNull()
        if (first == null) {
            if (!canvas.hasStrokes()) onEditAction(action)
        } else select(first, action)
    }

    private fun select(value: String, followUp: KeyboardAction? = null) {
        if (!containsCandidate(value)) return
        val ticket = revision
        val row = rowRevision
        val result = onCandidateSelected(value)
        // Cancellation stops the suffix, but a delivered or uncertain character must still
        // retire. A replacement row belongs to a different selection, even for the same glyph.
        if (rowRevision != row || result == CommitTextResult.REJECTED) return
        // Clearing publishes one empty stroke update. Any further change retires the suffix.
        canvas.clear()
        if (result == CommitTextResult.ACCEPTED && followUp != null && revision == ticket + 1) {
            onEditAction(followUp)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) cancelPendingInputEvents()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        revision++
    }

    private fun retireCandidates() {
        // Pen down retires the old controls without cancelling the stroke that just started.
        rowRevision = ++revision
        candidateScroll.cancelPendingInputEvents()
        failureRow.cancelPendingInputEvents()
        editControls.cancelPendingInputEvents()
        for (index in 0 until candidateRow.childCount) candidateRow.getChildAt(index).setOnClickListener(null)
        candidateRow.removeAllViews()
    }

    fun renderCandidates(values: List<String>, completed: Boolean = false) {
        retireCandidates()
        failureRow.isVisible = false
        candidateScroll.isVisible = true
        candidates = values.take(16)
        candidateScroll.scrollTo(0, 0)
        if (candidates.isEmpty()) {
            candidateRow.addView(TextView(context).apply {
                text = context.getString(when {
                    !canvas.hasStrokes() -> R.string.handwriting_hint
                    completed -> R.string.handwriting_no_match
                    else -> R.string.handwriting_recognizing
                })
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY))
                setPadding(dp(12), 0, dp(12), 0)
            }, LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)))
            return
        }
        candidates.forEach { value ->
            candidateRow.addView(buttonForCandidate(value), LayoutParams(dp(54), dp(48)))
        }
    }

    fun showFailure(resourceUnavailable: Boolean) {
        retireCandidates()
        candidates = emptyList()
        this.resourceUnavailable = resourceUnavailable
        failureMessage.setText(if (resourceUnavailable) R.string.handwriting_resource_unavailable else R.string.handwriting_unavailable)
        failureAction.setText(if (resourceUnavailable) R.string.handwriting_manage_resources else R.string.handwriting_retry)
        failureAction.contentDescription = if (resourceUnavailable) context.getString(R.string.handwriting_manage_resources_description)
            else failureAction.text
        candidateScroll.isVisible = false
        failureRow.isVisible = true
    }

    private fun buttonForCandidate(value: String) = button(R.string.handwriting_candidate) {
        select(value)
    }.apply {
        text = value
        contentDescription = context.getString(R.string.handwriting_candidate_value, value)
        textSize = 22f
    }

    fun clear() { canvas.clear() }
    fun setFullScreen(value: Boolean) {
        fullScreen = value
        val label = if (value) R.string.handwriting_exit_fullscreen else R.string.handwriting_fullscreen
        fullScreenButton.contentDescription = context.getString(label)
        fullScreenButton.tooltipText = fullScreenButton.contentDescription
    }
    fun isFullScreen(): Boolean = fullScreen
    fun containsCandidate(value: String): Boolean = value in candidates && canvas.hasStrokes()
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
