package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

/** A labelled, focus-free draft surface. Only the host owns the actual input. */
internal class StegoFieldView(context: Context, label: Int, hint: Int) : LinearLayout(context) {
    constructor(context: Context) : this(context, R.string.stego_cover, R.string.stego_cover_hint)

    private var expandedText = false
    private var fullyRevealed = false
    private var activeField = false
    private val revealCaret = Runnable { body.bringPointIntoView(caretOffset) }
    private var caretOffset = 0
    private val selectedBackground by lazy { fieldBackground(true) }
    private val idleBackground by lazy { fieldBackground(false) }
    val title = MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
        setText(label); isAllCaps = false; minWidth = 0; minimumWidth = 0
        textSize = 14f; letterSpacing = 0f
        typeface = android.graphics.Typeface.create(typeface, android.graphics.Typeface.BOLD)
        styleWorkPanelCommand()
        maxLines = 2; gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(dp(4), 0, dp(4), 0); filterTouchesWhenObscured = true
    }
    private val editing = TextView(context).apply {
        setText(R.string.stego_editing); textSize = 12f; isSaveEnabled = false
        setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary))
    }
    private val expand = MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
        minWidth = 0; minimumWidth = 0; isAllCaps = false; textSize = 12f
        letterSpacing = 0f; styleWorkPanelCommand(); setPadding(0, 0, 0, 0)
        filterTouchesWhenObscured = true; visibility = GONE
        setOnClickListener { expandedText = !expandedText; renderExpansion() }
    }
    val body = DraftTextView(context).apply {
        textSize = 16f; minHeight = dp(48); maxLines = 3
        gravity = Gravity.TOP or Gravity.START
        setPadding(dp(12), dp(4), dp(12), dp(4))
        setHint(hint)
        isClickable = true; isFocusable = false; isSaveEnabled = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        orientation = VERTICAL; isSaveEnabled = false
        addView(LinearLayout(context).apply {
            isBaselineAligned = false; gravity = Gravity.CENTER_VERTICAL
            addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { title.minHeight = dp(48) })
            addView(editing, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(expand, LayoutParams(dp(48), dp(48)))
        })
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        setPadding(0, 0, 0, dp(4))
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
        editing.visibility = if (active) VISIBLE else GONE
        val background = if (active) selectedBackground else idleBackground
        if (body.background !== background) body.background = background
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

    private fun fieldBackground(active: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        val surface = MaterialColors.getColor(body, com.google.android.material.R.attr.colorSurface)
        val primary = MaterialColors.getColor(body, com.google.android.material.R.attr.colorPrimary)
        setColor(MaterialColors.layer(surface, primary, if (active) 0.08f else 0.025f))
        setStroke(dp(if (active) 2 else 1), MaterialColors.getColor(body,
            if (active) com.google.android.material.R.attr.colorPrimary else com.google.android.material.R.attr.colorOutline))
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
