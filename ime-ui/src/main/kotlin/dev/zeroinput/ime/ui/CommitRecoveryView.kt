package dev.zeroinput.ime.ui

import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import dev.zeroinput.ime.core.CommitRecoveryAction
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.InputSessionState

/** Occupies the existing candidate header while the editor's submission needs attention. */
internal class CommitRecoveryView(context: Context) : LinearLayout(context) {
    var onAction: (InputSessionState, CommitRecoveryAction) -> Unit = { _, _ -> }
    private var pending: InputSessionState? = null
    val hasPendingEdit: Boolean get() = pending != null
    private val status = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 13f
        includeFontPadding = false
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setPadding(dp(4), 0, dp(4), 0)
    }
    private val retry = actionButton(CommitRecoveryAction.RETRY).apply {
        contentDescription = context.getString(R.string.commit_retry_description)
    }
    private val dismiss = actionButton(CommitRecoveryAction.DISMISS)
    private val actions = LinearLayout(context).apply {
        isBaselineAligned = false
        addView(retry, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(dismiss, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.25f))
    }
    private val outcome: CommitTextResult? get() = pending?.commitFailure
    private var inline = false
    private var compact = false

    init {
        visibility = GONE
        isBaselineAligned = false
        addView(status)
        addView(actions)
        setInline(false)
    }

    fun render(state: InputSessionState?) {
        if (pending === state) return
        // Identical labels can belong to a new attempt or a different editor.
        cancelPendingInputEvents()
        val previous = outcome
        pending = state
        if (previous == outcome) return
        if (inline) setInline(true)
        updateLabels()
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        // Android removes posted clicks, but a held button can still click on UP.
        retry.isPressed = false
        dismiss.isPressed = false
    }

    fun setInline(inline: Boolean) {
        this.inline = inline
        orientation = if (inline) HORIZONTAL else VERTICAL
        status.layoutParams = if (inline) LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            else LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        val actionWeight = if (outcome == CommitTextResult.UNKNOWN) 1f else 2f
        actions.layoutParams = if (inline) LayoutParams(0, LayoutParams.MATCH_PARENT, actionWeight)
            else LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val compactLabels = inline && MeasureSpec.getSize(widthMeasureSpec) < dp(360)
        if (compact != compactLabels) {
            compact = compactLabels
            updateLabels()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun updateLabels() {
        val rejected = outcome == CommitTextResult.REJECTED
        val statusLabel = if (rejected) R.string.commit_recovery_rejected else R.string.commit_recovery_uncertain
        val shortStatus = if (rejected) R.string.commit_recovery_rejected_compact else R.string.commit_recovery_uncertain_compact
        status.setText(if (compact) shortStatus else statusLabel)
        status.contentDescription = if (compact) context.getString(statusLabel) else null
        retry.setText(if (compact) R.string.commit_retry_compact else R.string.commit_retry)
        retry.visibility = if (rejected) VISIBLE else GONE
        val dismissLabel = if (rejected) R.string.commit_discard else R.string.commit_end_wait
        dismiss.setText(if (compact && rejected) R.string.commit_discard_compact else dismissLabel)
        dismiss.contentDescription = if (compact && rejected) context.getString(dismissLabel) else null
    }

    private fun actionButton(action: CommitRecoveryAction) = MaterialButton(context).apply {
        isAllCaps = false
        includeFontPadding = false
        letterSpacing = 0f
        textSize = 13f
        minWidth = 0
        minimumWidth = 0
        insetTop = 0
        insetBottom = 0
        setPadding(dp(2), 0, dp(2), 0)
        filterTouchesWhenObscured = true
        setOnClickListener { if (isShown) pending?.let { onAction(it, action) } }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
