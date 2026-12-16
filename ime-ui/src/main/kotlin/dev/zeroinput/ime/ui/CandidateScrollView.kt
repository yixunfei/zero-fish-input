package dev.zeroinput.ime.ui

import android.content.Context
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import android.widget.HorizontalScrollView
import dev.zeroinput.engine.api.PageDirection

// ScrollView and HorizontalScrollView keep flinging after scrollTo. A zero-distance
// smooth scroll replaces that fling, but can still intercept the next DOWN. The
// immediate second request aborts the animation within Android's scroll gap.
internal inline fun stopViewportScroll(smoothScrollBy: (Int, Int) -> Unit) {
    smoothScrollBy(0, 0)
    smoothScrollBy(0, 0)
}

/** Uses native drag/fling; loading extends the content without consuming the gesture. */
internal class CandidateScrollView(context: Context) : HorizontalScrollView(context) {
    var onPageChanged: (PageDirection) -> Unit = {}
    var canLoad: (PageDirection) -> Boolean = { false }
    private var attempted: PageDirection? = null
    private var pending: Runnable? = null
    private var cancelled = false

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isSaveEnabled = false
        ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                if (canLoad(PageDirection.NEXT)) info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_FORWARD)
                if (canLoad(PageDirection.PREVIOUS)) info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_BACKWARD)
            }
        })
    }

    override fun onScrollChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        super.onScrollChanged(x, y, oldX, oldY)
        checkEdge(if (x < oldX) PageDirection.PREVIOUS else PageDirection.NEXT)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.isCancelledRelease) {
            cancelPaging()
            return event.dispatchAsCancel { super.dispatchTouchEvent(it) }
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) beginBrowse()
        val consumed = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            checkEdge(PageDirection.NEXT)
            checkEdge(PageDirection.PREVIOUS)
        }
        return consumed
    }


    private fun beginBrowse() {
        cancelled = false
        attempted = null
    }

    /** Call only when the snapshot changes, so an identical render preserves queued paging. */
    fun resetPaging() {
        pending?.let(::removeCallbacks)
        pending = null
        beginBrowse()
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        cancelPaging()
    }

    private fun cancelPaging() {
        resetPaging()
        // A trailing UP or layout must not requeue the cancelled request.
        cancelled = true
        stopViewportScroll(::smoothScrollBy)
    }

    override fun onDetachedFromWindow() {
        resetPaging()
        super.onDetachedFromWindow()
    }

    fun resetToStart() {
        scrollTo(0, 0)
        stopViewportScroll(::smoothScrollBy)
    }

    fun checkEdge(direction: PageDirection) {
        if (!isShown || width == 0 || !canLoad(direction)) return
        val margin = (96 * resources.displayMetrics.density).toInt()
        val near = if (direction == PageDirection.NEXT) (getChildAt(0)?.width ?: 0) - width - scrollX <= margin
            else scrollX <= margin
        if (near) requestPage(direction)
    }

    private fun requestPage(direction: PageDirection) {
        if (cancelled || pending != null || attempted == direction) return
        val task = object : Runnable {
            override fun run() {
                if (pending !== this) return
                pending = null
                if (isShown && canLoad(direction)) onPageChanged(direction) else attempted = null
            }
        }
        pending = task
        attempted = direction
        if (!post(task)) resetPaging()
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val direction = when (action) {
            AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> PageDirection.NEXT
            AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> PageDirection.PREVIOUS
            else -> return super.performAccessibilityAction(action, arguments)
        }
        beginBrowse()
        if (super.performAccessibilityAction(action, arguments)) return true
        if (!canLoad(direction)) return false
        requestPage(direction)
        return true
    }
}
