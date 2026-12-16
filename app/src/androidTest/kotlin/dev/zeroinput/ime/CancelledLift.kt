package dev.zeroinput.ime

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View

@androidx.annotation.RequiresApi(33)
internal fun View.dispatchCancelledLift(x: Float = width / 2f, y: Float = height / 2f) {
    val now = SystemClock.uptimeMillis()
    val point = MotionEvent.PointerCoords().also { it.x = x; it.y = y }
    val pointer = MotionEvent.PointerProperties().apply { id = 0 }
    val up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, 1, arrayOf(pointer), arrayOf(point),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.FLAG_CANCELED)
    try { dispatchTouchEvent(up) } finally { up.recycle() }
}
