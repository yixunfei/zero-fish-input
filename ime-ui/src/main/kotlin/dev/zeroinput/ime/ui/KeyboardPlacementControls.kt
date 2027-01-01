package dev.zeroinput.ime.ui

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat

/** Window furniture has its own gesture ownership, independent of typing and handwriting. */
internal class KeyboardPlacementControls(context: Context) : LinearLayout(context) {
    var onDock: () -> Unit = {}
    var onFlip: () -> Unit = {}
    var onMinimize: () -> Unit = {}
    var onMove: (Float, Float, Boolean) -> Unit = { _, _, _ -> }
    var onResize: (Float, Float, Boolean) -> Unit = { _, _, _ -> }
    var onGestureStart: () -> Unit = {}
    var onGestureCancelled: () -> Unit = {}
    var onAccessibleAdjust: (Boolean, Int) -> Unit = { _, _ -> }
    var onAccessibleMoveHorizontal: (Int) -> Unit = {}
    private val move = button("↔", R.string.keyboard_move)
    private val flip = button("⇄", R.string.keyboard_change_hand)
    private val minimize = button("−", R.string.keyboard_minimize)
    private val resize = button("⤡", R.string.keyboard_resize)
    private var dragTarget: View? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isMotionEventSplittingEnabled = false
        addView(button("▤", R.string.keyboard_dock).apply { setOnClickListener { onDock() } })
        addView(move, LayoutParams(0, dp(48), 1f))
        addView(flip.apply { setOnClickListener { onFlip() } })
        addView(minimize.apply { setOnClickListener { onMinimize() } })
        addView(resize.apply {
            setOnTouchListener(DragListener { x, y, done -> onResize(x, y, done) })
            accessibleAdjustment(this, false)
        })
        move.setOnTouchListener(DragListener { x, y, done -> onMove(x, y, done) })
        accessibleAdjustment(move, true)
        ViewCompat.replaceAccessibilityAction(move, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_LEFT,
            context.getString(R.string.keyboard_move_left)) { _, _ ->
            onAccessibleMoveHorizontal(-1); true
        }
        ViewCompat.replaceAccessibilityAction(move, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_RIGHT,
            context.getString(R.string.keyboard_move_right)) { _, _ ->
            onAccessibleMoveHorizontal(1); true
        }
    }

    fun render(mode: KeyboardPlacementMode, expanded: Boolean) {
        move.isEnabled = mode == KeyboardPlacementMode.FLOATING
        flip.visibility = if (mode == KeyboardPlacementMode.FLOATING) GONE else VISIBLE
        minimize.visibility = if (mode == KeyboardPlacementMode.FLOATING) VISIBLE else GONE
        // Full-width panels ignore the compact size. Keep the other targets in place.
        resize.isEnabled = !expanded
        resize.visibility = if (expanded) INVISIBLE else VISIBLE
    }

    private fun accessibleAdjustment(view: View, moving: Boolean) {
        ViewCompat.replaceAccessibilityAction(view, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_FORWARD,
            context.getString(if (moving) R.string.keyboard_move_down else R.string.keyboard_enlarge)) { _, _ ->
            if (!view.isEnabled) false else { onAccessibleAdjust(moving, 1); true }
        }
        ViewCompat.replaceAccessibilityAction(view, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_BACKWARD,
            context.getString(if (moving) R.string.keyboard_move_up else R.string.keyboard_shrink)) { _, _ ->
            if (!view.isEnabled) false else { onAccessibleAdjust(moving, -1); true }
        }
    }

    private fun button(label: String, description: Int) = PlacementButton(context).apply {
        text = label
        contentDescription = context.getString(description)
        textSize = 20f
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        layoutParams = LayoutParams(dp(48), dp(48))
        setTextColor(com.google.android.material.color.MaterialColors.getColor(context,
            com.google.android.material.R.attr.colorOnSurface, android.graphics.Color.BLACK))
    }

    private class PlacementButton(context: Context) : androidx.appcompat.widget.AppCompatTextView(context) {
        override fun onCancelPendingInputEvents() {
            super.onCancelPendingInputEvents()
            isPressed = false
        }

        override fun performClick(): Boolean = super.performClick()
        override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        cancelDrag()
    }

    private fun cancelDrag() {
        if (dragTarget == null) return
        dragTarget = null
        requestDisallowInterceptTouchEvent(false)
        onGestureCancelled()
    }

    private inner class DragListener(val action: (Float, Float, Boolean) -> Unit) : OnTouchListener {
        private var x = 0f
        private var y = 0f
        private var startedAt = 0L
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            // Android can synthesize a cancel without the original down time.
            if (event.actionMasked != MotionEvent.ACTION_DOWN && dragTarget !== view) return true
            if ((event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_MOVE) &&
                event.downTime != startedAt) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelDrag()
                    dragTarget = view
                    startedAt = event.downTime
                    x = event.rawX
                    y = event.rawY
                    requestDisallowInterceptTouchEvent(true)
                    onGestureStart()
                }
                MotionEvent.ACTION_MOVE -> action(event.rawX - x, event.rawY - y, false)
                MotionEvent.ACTION_UP -> {
                    if (android.os.Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0) {
                        cancelDrag()
                        return true
                    }
                    dragTarget = null
                    requestDisallowInterceptTouchEvent(false)
                    action(event.rawX - x, event.rawY - y, true)
                    view.performClick()
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancelDrag()
            }
            return true
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
