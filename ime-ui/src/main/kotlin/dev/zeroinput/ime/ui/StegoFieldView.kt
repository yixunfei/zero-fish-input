package dev.zeroinput.ime.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors

/** A labelled, focus-free draft surface. Only the host owns the actual input. */
internal class StegoFieldView(context: Context, label: Int, hint: Int) : LinearLayout(context) {
    constructor(context: Context) : this(context, R.string.stego_cover, R.string.stego_cover_hint)

    private var expandedText = false
    private var fullyRevealed = false
    private var activeField = false
    private val revealCaret = Runnable { body.bringPointIntoView(caretOffset) }
    private var caretOffset = 0
    private val selectedBackground by lazy { workPanelFieldBackground(true) }
    private val idleBackground by lazy { workPanelFieldBackground(false) }
    private val primary = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary)
    private val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    val title = PanelButton(context, com.google.android.material.R.attr.borderlessButtonStyle).apply {
        setText(label); isAllCaps = false; minWidth = 0; minimumWidth = 0
        textSize = 13f; letterSpacing = 0f
        setTextColor(onSurface)
        typeface = android.graphics.Typeface.create(typeface, android.graphics.Typeface.BOLD)
        insetTop = 0; insetBottom = 0
        maxLines = 2; gravity = Gravity.CENTER
        setPadding(0, 0, 0, 0); filterTouchesWhenObscured = true
    }
    private val editing = TextView(context).apply {
        setText(R.string.stego_editing); textSize = 11f; isSaveEnabled = false
        setTextColor(primary)
        gravity = Gravity.CENTER
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val labelArea = FrameLayout(context).apply {
        addView(title, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(editing, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
            .apply { bottomMargin = dp(3) })
    }
    private val expand = PanelButton(context, com.google.android.material.R.attr.borderlessButtonStyle).apply {
        minWidth = 0; minimumWidth = 0; isAllCaps = false; textSize = 12f
        letterSpacing = 0f; setPadding(0, 0, 0, 0)
        filterTouchesWhenObscured = true; visibility = GONE
        setOnClickListener { expandedText = !expandedText; renderExpansion() }
    }
    val body = DraftTextView(context).apply {
        styleWorkPanelInput()
        minHeight = dp(48); maxLines = 3
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(dp(8), dp(4), dp(8), dp(4))
        setHint(hint)
        isClickable = true; isFocusable = false; isSaveEnabled = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val heading = LinearLayout(context).apply {
        isBaselineAligned = false
        addView(labelArea, LayoutParams(0, maxOf(dp(48), title.lineHeight + editing.lineHeight + dp(4)), 1f))
        addView(expand, LayoutParams(dp(48), dp(48)))
    }
    private val labelWidth = maxOf(dp(84), title.paint.measureText(title.text.toString()).toInt() + dp(12))

    init {
        isSaveEnabled = false
        isBaselineAligned = false
        addView(heading, LayoutParams(labelWidth, LayoutParams.WRAP_CONTENT))
        addView(body, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Give long messages and narrow split windows the entire line for text.
        val stacked = expand.isVisible || fullyRevealed ||
            MeasureSpec.getSize(widthMeasureSpec) < labelWidth + dp(152)
        orientation = if (stacked) VERTICAL else HORIZONTAL
        heading.layoutParams.width = if (stacked) LayoutParams.MATCH_PARENT else labelWidth
        (body.layoutParams as LayoutParams).apply {
            width = if (stacked) LayoutParams.MATCH_PARENT else 0
            weight = if (stacked) 0f else 1f
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun render(value: StegoFieldUi?, active: Boolean, enabled: Boolean, expanded: Boolean) {
        val text = value?.text.orEmpty()
        val textChanged = body.text.toString() != text
        val activated = active && !activeField
        if (textChanged) body.text = text
        fullyRevealed = expanded; activeField = active
        expand.visibility = if (!expanded && (text.length > 48 || '\n' in text)) VISIBLE else GONE
        expand.isEnabled = enabled
        renderExpansion()
        body.isEnabled = enabled; title.isEnabled = enabled
        title.isSelected = active
        if (editing.isVisible != active) {
            editing.isVisible = active
            title.setPadding(0, 0, 0, if (active) editing.lineHeight + dp(2) else 0)
            title.setTextColor(if (active) primary else onSurface)
        }
        val outline = if (active) selectedBackground else idleBackground
        if (background !== outline) background = outline
        body.renderCaret(if (active && enabled) value?.caret else null, value?.preeditLength ?: 0)
        if (!active || !enabled) body.removeCallbacks(revealCaret)
        else value?.caret?.let {
            val offset = (it.offset + value.preeditLength).coerceIn(0, body.length())
            if (activated || textChanged || offset != caretOffset) {
                caretOffset = offset
                body.removeCallbacks(revealCaret)
                body.post(revealCaret)
            }
        }
    }

    private fun renderExpansion() {
        body.maxLines = if (fullyRevealed || expandedText) Int.MAX_VALUE else if (activeField) 5 else 2
        expand.setText(if (expandedText) R.string.stego_collapse_text else R.string.stego_expand_text)
        expand.contentDescription = context.getString(if (expandedText) R.string.stego_collapse_section else R.string.stego_expand_section,
            title.text)
    }

    fun clear() {
        body.removeCallbacks(revealCaret)
        body.text = ""; body.renderCaret(null); expandedText = false; expand.visibility = GONE
    }
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
}
