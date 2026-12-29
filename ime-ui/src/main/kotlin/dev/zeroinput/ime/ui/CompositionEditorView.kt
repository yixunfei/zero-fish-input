package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.appcompat.widget.AppCompatTextView
import dev.zeroinput.engine.api.CompositionSelection
import dev.zeroinput.engine.api.EngineSnapshot

/** A focus-free editor for engine input; it never opens Android's text/clipboard menu. */
internal class CompositionEditorView(context: Context) : AppCompatTextView(context) {
    var onSelection: (CompositionSelection, String) -> Unit = { _, _ -> }
    private var input = ""
    private var editableText = ""
    private var rawOffsets = intArrayOf(0)
    private var displayOffsets = intArrayOf(0)
    private var selection: CompositionSelection? = null
    private var preview: CompositionSelection? = null
    private var touching = false
    private var selecting = false
    private var anchor = 0
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var heldCharacter = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val marker = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hold = Runnable {
        if (touching) {
            selecting = true
            heldCharacter = true
            anchor = anchor.coerceAtMost((input.length - 1).coerceAtLeast(0))
            preview = CompositionSelection(anchor, (anchor + 1).coerceAtMost(input.length))
            invalidate()
        }
    }

    init {
        textSize = 16f
        gravity = Gravity.CENTER_VERTICAL
        setSingleLine()
        setHorizontallyScrolling(true)
        setPadding(dp(8), 0, dp(8), 0)
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        isFocusable = false
        setTextIsSelectable(false)
        ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                selection?.let {
                    info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SET_SELECTION)
                    val next = AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_NEXT_AT_MOVEMENT_GRANULARITY
                    val previous = AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY
                    // TextView can add both actions itself. A range can still collapse at either edge.
                    if (it.end < input.length || it.start != it.end) info.addAction(next) else info.removeAction(next)
                    if (it.end > 0 || it.start != it.end) info.addAction(previous) else info.removeAction(previous)
                    info.movementGranularities = AccessibilityNodeInfoCompat.MOVEMENT_GRANULARITY_CHARACTER
                    info.setTextSelection(displayOffsets[it.lower], displayOffsets[it.upper])
                }
            }
        })
    }

    fun render(snapshot: EngineSnapshot, label: String) {
        val next = snapshot.selection?.takeIf { snapshot.isComposing && it.isValidFor(snapshot.rawInput) }
        val candidate = snapshot.candidates.getOrNull(snapshot.highlightedIndex)
        val match = candidate?.pinyinMatch?.takeIf {
            it.start in snapshot.rawInput.indices && it.end in (it.start + 1)..snapshot.rawInput.length &&
                it.spelling.replace(" ", "") == snapshot.rawInput.substring(it.start, it.end)
        }
        val editable = when {
            next == null -> snapshot.rawInput
            match != null -> {
                val matched = listOf(snapshot.rawInput.take(match.start), match.spelling).filter(String::isNotEmpty).joinToString(" ")
                if (match.end < snapshot.rawInput.length) "$matched · ${snapshot.rawInput.drop(match.end)}" else matched
            }
            label.replace(" ", "") == snapshot.rawInput -> label
            else -> snapshot.rawInput
        }
        val reading = candidate?.comment.orEmpty()
        val display = when {
            next == null -> label
            match != null && reading.isNotEmpty() && match.spelling.replace('\'', ' ').trimEnd() != reading ->
                context.getString(R.string.pinyin_matched_reading, editable, reading)
            else -> editable
        }
        val displayChanged = text.toString() != display
        if (input != snapshot.rawInput || selection != next || editableText != editable || displayChanged) clearGesture()
        if (input != snapshot.rawInput || editableText != editable || displayChanged) {
            setOffsets(snapshot.rawInput, editable, display.length)
        }
        input = snapshot.rawInput
        editableText = editable
        selection = next
        if (displayChanged) text = display
        isClickable = next != null
        val announced = if (match != null && match.end < input.length)
            context.getString(R.string.pinyin_remaining_input, display) else display
        contentDescription = if (next != null) context.getString(R.string.pinyin_edit_description, announced) else announced
        if (next != null) post { revealCaret() } else scrollTo(0, 0)
        invalidate()
    }

    private fun setOffsets(raw: String, editable: String, displayedLength: Int) {
        rawOffsets = IntArray(maxOf(editable.length, displayedLength) + 1)
        displayOffsets = IntArray(raw.length + 1)
        var offset = 0
        for (index in editable.indices) {
            if (raw.getOrNull(offset) == editable[index]) offset++
            rawOffsets[index + 1] = offset
            displayOffsets[offset] = index + 1
        }
        rawOffsets.fill(offset, fromIndex = editable.length + 1)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selection == null) return false
        if (event.pointerCount > 1 || event.isCancelledRelease) { cancelGesture(); return true }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                clearGesture()
                touching = true
                downX = event.x
                downY = event.y
                lastX = event.x
                anchor = offset(event)
                val range = selection
                selecting = range != null && range.start != range.end &&
                    (anchor == range.start || anchor == range.end)
                if (selecting) anchor = if (anchor == range?.start) range.end else requireNotNull(range).start
                preview = CompositionSelection(anchor, offset(event))
                parent?.requestDisallowInterceptTouchEvent(true)
                if (!selecting) postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (touching) {
                updateDrag(event)
                revealCaret()
            }
            MotionEvent.ACTION_UP -> if (touching) {
                removeCallbacks(hold)
                // A final move may be missing. Reusing the same x after auto-scroll would move twice.
                if (event.x != lastX) updateDrag(event)
                performClick()
                clearGesture()
            }
            MotionEvent.ACTION_CANCEL -> cancelGesture()
        }
        invalidate()
        return true
    }

    private fun updateDrag(event: MotionEvent) {
        lastX = event.x
        if (!event.withinCaretSlop(downX, downY, slop)) {
            removeCallbacks(hold)
            heldCharacter = false
        }
        if (heldCharacter) return
        val position = offset(event)
        preview = if (selecting) CompositionSelection(anchor, position) else CompositionSelection(position)
    }

    override fun performClick(): Boolean {
        super.performClick()
        val target = preview ?: selection ?: return false
        onSelection(target, input)
        return true
    }

    private fun cancelGesture() {
        if (!touching) return
        clearGesture()
        // Dragging may have scrolled the actual selection out of view.
        revealCaret()
    }

    private fun clearGesture() {
        touching = false
        selecting = false
        heldCharacter = false
        preview = null
        removeCallbacks(hold)
        invalidate()
    }

    private fun offset(event: MotionEvent): Int =
        rawOffsets[getOffsetForPosition(event.x, event.y).coerceIn(rawOffsets.indices)]

    private fun revealCaret() {
        val range = preview ?: selection ?: return
        val textLayout = layout ?: return
        val x = textLayout.getPrimaryHorizontal(displayOffsets[range.end])
        val available = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        val target = when {
            x < scrollX -> x.toInt()
            x > scrollX + available - dp(2) -> (x - available + dp(2)).toInt()
            else -> scrollX
        }
        scrollTo(target.coerceAtLeast(0), 0)
    }

    override fun onDraw(canvas: Canvas) {
        val range = preview ?: selection
        val textLayout = layout
        if (range != null && textLayout != null && range.isValidFor(input)) {
            val top = totalPaddingTop.toFloat()
            val bottom = top + textLayout.height
            val start = totalPaddingLeft + textLayout.getPrimaryHorizontal(displayOffsets[range.lower])
            val end = totalPaddingLeft + textLayout.getPrimaryHorizontal(displayOffsets[range.upper])
            marker.color = currentTextColor
            marker.alpha = if (range.start == range.end) 255 else 48
            canvas.drawRect(start, top, if (range.start == range.end) start + dp(2) else end, bottom, marker)
        }
        super.onDraw(canvas)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val current = selection ?: return super.performAccessibilityAction(action, arguments)
        val target = when (action) {
            AccessibilityNodeInfoCompat.ACTION_SET_SELECTION -> CompositionSelection(
                rawOffsets.getOrNull(arguments?.getInt(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_SELECTION_START_INT, -1)
                    ?: -1) ?: return false,
                rawOffsets.getOrNull(arguments?.getInt(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_SELECTION_END_INT, -1)
                    ?: -1) ?: return false)
            AccessibilityNodeInfoCompat.ACTION_NEXT_AT_MOVEMENT_GRANULARITY,
            AccessibilityNodeInfoCompat.ACTION_PREVIOUS_AT_MOVEMENT_GRANULARITY -> {
                val step = if (action == AccessibilityNodeInfoCompat.ACTION_NEXT_AT_MOVEMENT_GRANULARITY) 1 else -1
                val end = (current.end + step).coerceIn(0, input.length)
                CompositionSelection(if (arguments?.getBoolean(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_EXTEND_SELECTION_BOOLEAN) == true)
                    current.start else end, end)
            }
            else -> return super.performAccessibilityAction(action, arguments)
        }
        if (target == current || !target.isValidFor(input)) return false
        onSelection(target, input)
        return true
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        cancelGesture()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) cancelGesture()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onDetachedFromWindow() { clearGesture(); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) cancelGesture()
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
