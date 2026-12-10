package dev.zeroinput.ime.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View

/** The button's click action is an instruction. Only a held pointer can authorize capture. */
internal class DictationTouch(
    private val begin: () -> Unit,
    private val end: (Boolean) -> Unit,
) : View.OnTouchListener {
    private var pointer = -1

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!view.isEnabled) return false
                pointer = event.getPointerId(0)
                view.isPressed = true
                view.parent.requestDisallowInterceptTouchEvent(true)
                begin()
            }
            MotionEvent.ACTION_UP -> finish(view, event.getPointerId(0) == pointer)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> finish(view, false)
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(pointer)
                if (index < 0 || event.getX(index) !in 0f..view.width.toFloat() ||
                    event.getY(index) !in 0f..view.height.toFloat()) finish(view, false)
            }
        }
        return true
    }

    fun finish(view: View, released: Boolean) {
        if (pointer < 0) return
        pointer = -1
        view.isPressed = false
        view.parent?.requestDisallowInterceptTouchEvent(false)
        end(released)
    }
}
