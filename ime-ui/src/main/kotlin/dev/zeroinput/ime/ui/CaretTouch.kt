package dev.zeroinput.ime.ui

import android.view.MotionEvent
import kotlin.math.abs

/** A batched move can leave the tap area and return before Android dispatches it. */
internal fun MotionEvent.withinCaretSlop(downX: Float, downY: Float, slop: Int): Boolean {
    // Stop treating the gesture as stationary if the whole batch cannot be checked cheaply.
    if (pointerCount != 1 || historySize > 32) return false
    fun inside(px: Float, py: Float) = abs(px - downX) <= slop && abs(py - downY) <= slop
    if (!inside(x, y)) return false
    for (i in 0 until historySize) {
        if (!inside(getHistoricalX(i), getHistoricalY(i))) return false
    }
    return true
}
