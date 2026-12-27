package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.drawable.toDrawable
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.CandidateKind
import com.google.android.material.color.MaterialColors

internal class CandidateItemView(context: Context) : AppCompatTextView(context) {
    var onSelected: (Int) -> Unit = {}
    var onHold: (() -> Unit)? = null
        set(value) {
            removeCallbacks(longPress)
            field = value
            isLongClickable = value != null
        }
    private val longPress = Runnable {
        if (holding && touchRevision == bindingRevision && isAttachedToWindow) performLongClick()
    }

    override fun performLongClick(): Boolean {
        val action = onHold ?: return super.performLongClick()
        holding = false
        isPressed = false
        action()
        return true
    }

    private var index = -1
    private var bindingRevision = 0L
    private var touchRevision: Long? = null
    private var inTouchSequence = false
    private var holding = false
    private val highlightColor: Int
    private var boundCandidate: Candidate? = null
    private var expandedAppearance: ExpandedCandidateAppearance? = null
    private var compactLayout = false

    init {
        setTextColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, Color.BLACK))
        highlightColor = MaterialColors.getColor(context, com.google.android.material.R.attr.colorSecondaryContainer, 0xffd5eadf.toInt())
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), highlightColor.toDrawable())
            addState(intArrayOf(android.R.attr.state_selected), highlightColor.toDrawable())
            addState(intArrayOf(), Color.TRANSPARENT.toDrawable())
        }
        gravity = Gravity.CENTER
        textSize = 18f
        letterSpacing = 0f
        minWidth = dp(48)
        setPadding(dp(6), 0, dp(6), 0)
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        isClickable = true
        isFocusable = true
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (index >= 0 && (touchRevision == null || (inTouchSequence && touchRevision == bindingRevision))) {
            onSelected(index)
        }
        touchRevision = null
        inTouchSequence = false
        return true
    }

    fun matches(candidates: List<Candidate>): Boolean =
        index >= 0 && boundCandidate == candidates.getOrNull(index)

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        resetTouchState()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) resetTouchState()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) resetTouchState()
    }

    override fun onDetachedFromWindow() {
        resetTouchState()
        super.onDetachedFromWindow()
    }

    private fun resetTouchState() {
        cancelPendingTouch()
        // Lifecycle-driven interruption means no further UP/CANCEL will arrive;
        // non-touch activation (TalkBack, keyboard) must not inherit stale touch state.
        touchRevision = null
        inTouchSequence = false
    }

    fun cancelPendingTouch() {
        if (touchRevision == null) return
        // Keep the old revision until release so a delayed performClick is rejected too.
        bindingRevision++
        removeCallbacks(longPress)
        holding = false
        isPressed = false
    }

    fun bind(candidate: Candidate, visibleIndex: Int, highlighted: Boolean) {
        val previous = boundCandidate
        // A new selection target can have exactly the same visible text.
        if (previous == candidate && index == visibleIndex) {
            if (isSelected != highlighted) isSelected = highlighted
            return
        }
        cancelPendingTouch()
        boundCandidate = candidate
        index = visibleIndex
        val textChanged = previous?.text != candidate.text
        if (textChanged || previous?.kind != candidate.kind) {
            val label = if (candidate.kind == CandidateKind.RELATED_READING)
                context.getString(R.string.related_candidate, candidate.text) else candidate.text
            if (text != label) text = label
        }
        if (textChanged) contentDescription = context.getString(R.string.candidate_description, candidate.text)
        if (previous?.comment != candidate.comment) {
            androidx.appcompat.widget.TooltipCompat.setTooltipText(this, candidate.comment.takeIf(String::isNotBlank))
        }
        isSelected = highlighted
    }

    fun clear() {
        onHold = null
        if (index < 0) return
        cancelPendingTouch()
        boundCandidate = null
        index = -1
        text = ""
        contentDescription = null
        androidx.appcompat.widget.TooltipCompat.setTooltipText(this, null)
    }

    fun setCompactLayout(value: Boolean) {
        if (compactLayout == value) return
        cancelPendingTouch()
        compactLayout = value
        // Keep the 48dp row height while using the available width efficiently
        // on narrow screens; 44dp cells let four short choices fit the row.
        minWidth = dp(if (value) 44 else 48)
        val horizontalPadding = dp(if (value) 0 else 6)
        setPadding(horizontalPadding, 0, horizontalPadding, 0)
        requestLayout()
    }

    fun applyExpandedAppearance(appearance: ExpandedCandidateAppearance) {
        if (expandedAppearance == appearance) return
        expandedAppearance = appearance
        cancelPendingTouch()
        val density = appearance.density
        minHeight = dp(density.minimumHeight)
        textSize = appearance.textSize.toFloat()
        gravity = if (appearance.layout == ExpandedCandidateLayout.LIST) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
        setPadding(dp(density.horizontalPadding), dp(density.verticalPadding),
            dp(density.horizontalPadding), dp(density.verticalPadding))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchRevision = bindingRevision
                inTouchSequence = true
                if (onHold != null) postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                holding = true
                isPressed = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (holding && !stayedOnKey(event)) cancelPendingTouch()
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                val click = holding && stayedOnKey(event)
                holding = false
                isPressed = false
                if (click) performClick()
                touchRevision = null
                inTouchSequence = false
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress)
                holding = false
                isPressed = false
                touchRevision = null
                inTouchSequence = false
            }
        }
        return true
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
