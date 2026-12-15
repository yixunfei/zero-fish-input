package dev.zeroinput.ime

import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.TextView
import androidx.core.view.descendants
import dev.zeroinput.ime.ui.KeyboardPanel
import org.junit.Assert.assertTrue

internal fun KeyboardPanel.glideKeyCenter(code: Char): Pair<Float, Float> {
    val key = descendants.filterIsInstance<TextView>().first {
        it.text.toString() == code.toString() || it.text.toString().startsWith("$code ")
    }
    val rect = Rect()
    key.getDrawingRect(rect)
    offsetDescendantRectToMyCoords(key, rect)
    assertTrue("Public key $code bounds $rect exceed ${width}x$height",
        rect.left >= 0 && rect.top >= 0 && rect.right <= width && rect.bottom <= height)
    return rect.exactCenterX() to rect.exactCenterY()
}

/** Interpolate the same public stroke on the preview and the active IME. */
internal fun KeyboardPanel.traceGlide(
    code: String,
    stepsPerKey: Int = 1,
    interval: Long = 30L,
    cancel: Boolean = false,
): List<Pair<Float, Float>> {
    val centers = code.map(::glideKeyCenter)
    val start = SystemClock.uptimeMillis()
    var time = start
    fun send(action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(start, time, action, x, y, 0)
        try { dispatchTouchEvent(event) } finally { event.recycle() }
        time += interval
    }
    send(MotionEvent.ACTION_DOWN, centers.first().first, centers.first().second)
    for ((from, to) in centers.zipWithNext()) {
        for (step in 1..stepsPerKey) {
            val t = step.toFloat() / stepsPerKey
            send(MotionEvent.ACTION_MOVE, from.first + t * (to.first - from.first),
                from.second + t * (to.second - from.second))
        }
    }
    send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, centers.last().first, centers.last().second)
    return centers
}
