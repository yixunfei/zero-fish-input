package dev.zeroinput.ime

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup

/** Deliver the tap through the same parents that intercept or split real pointer events. */
@androidx.annotation.RequiresApi(33)
internal fun View.dispatchTestTap(target: View, cancelled: Boolean) {
    val bounds = android.graphics.Rect()
    target.getDrawingRect(bounds)
    if (target !== this) (this as ViewGroup).offsetDescendantRectToMyCoords(target, bounds)
    val x = bounds.exactCenterX()
    val y = bounds.exactCenterY()
    check(x >= 0 && x < width && y >= 0 && y < height)
    val time = SystemClock.uptimeMillis()
    fun send(action: Int) {
        val event = MotionEvent.obtain(time, time, action, x, y, 0)
        try { check(dispatchTouchEvent(event)) } finally { event.recycle() }
    }
    send(MotionEvent.ACTION_DOWN)
    if (cancelled) dispatchCancelledLift(x, y) else send(MotionEvent.ACTION_UP)
}

@androidx.annotation.RequiresApi(33)
internal fun View.dispatchCancelledLift(x: Float = width / 2f, y: Float = height / 2f) {
    val now = SystemClock.uptimeMillis()
    val point = MotionEvent.PointerCoords().also { it.x = x; it.y = y }
    val pointer = MotionEvent.PointerProperties().apply { id = 0 }
    val up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, 1, arrayOf(pointer), arrayOf(point),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.FLAG_CANCELED)
    try { dispatchTouchEvent(up) } finally { up.recycle() }
}
