package dev.zeroinput.ime.ui

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import dev.zeroinput.engine.api.PageDirection
import kotlin.math.abs

internal enum class SwipeAxis { HORIZONTAL, VERTICAL }

/** Owns a single-axis drag only after cancelling its child's pending click. */
internal class HorizontalSwipeFrameLayout @JvmOverloads constructor(
    context: Context,
    private val axis: SwipeAxis = SwipeAxis.HORIZONTAL,
) : FrameLayout(context) {
    var canSwipe: (PageDirection) -> Boolean = { true }
    var onSwipe: (PageDirection) -> Unit = {}
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val distance = maxOf(slop * 2f, 48 * resources.displayMetrics.density)
    private var startX = 0f
    private var startY = 0f
    private var nextAllowed = false
    private var previousAllowed = false
    private var abandoned = false
    private var dragging = false

    init {
        // Empty grids have no child that consumes DOWN. Keep the gesture stream
        // on this surface while leaving accessibility focus on its controls.
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.isCancelledRelease) {
            val owned = dragging
            cancelSwipe()
            return owned || event.dispatchAsCancel { super.dispatchTouchEvent(it) }
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelSwipe()
            abandoned = false
            startX = event.x
            startY = event.y
            nextAllowed = canSwipe(PageDirection.NEXT)
            previousAllowed = canSwipe(PageDirection.PREVIOUS)
        }
        if (event.pointerCount > 1) abandoned = true
        val primary = primaryDelta(event)
        val secondary = secondaryDelta(event)
        val direction = if (primary < 0) PageDirection.NEXT else PageDirection.PREVIOUS
        if (!abandoned && !dragging && event.actionMasked == MotionEvent.ACTION_MOVE) {
            if (abs(secondary) > slop && abs(secondary) >= abs(primary)) abandoned = true
            val allowed = if (direction == PageDirection.NEXT) nextAllowed else previousAllowed
            if (allowed && abs(primary) >= distance && abs(primary) > abs(secondary) * 1.5f) {
                dragging = true
                event.dispatchAsCancel { super.dispatchTouchEvent(it) }
                parent?.requestDisallowInterceptTouchEvent(true)
            }
        }
        if (!dragging) return super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val allowed = if (direction == PageDirection.NEXT) nextAllowed else previousAllowed
            val invoke = !abandoned && allowed && abs(primary) >= distance && abs(primary) > abs(secondary) * 1.5f
            cancelSwipe()
            if (invoke && canSwipe(direction)) onSwipe(direction)
        }
        return true
    }

    fun cancelSwipe() {
        abandoned = true
        dragging = false
        nextAllowed = false
        previousAllowed = false
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        cancelSwipe()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) cancelSwipe()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    private fun primaryDelta(event: MotionEvent): Float = if (axis == SwipeAxis.HORIZONTAL) {
        event.x - startX
    } else {
        event.y - startY
    }

    private fun secondaryDelta(event: MotionEvent): Float = if (axis == SwipeAxis.HORIZONTAL) {
        event.y - startY
    } else {
        event.x - startX
    }

    override fun onDetachedFromWindow() { cancelSwipe(); super.onDetachedFromWindow() }
}
