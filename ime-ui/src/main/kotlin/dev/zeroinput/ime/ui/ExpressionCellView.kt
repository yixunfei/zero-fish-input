package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatTextView
import java.io.Closeable
import java.lang.ref.WeakReference

/** A recycled row cannot turn a gesture begun on another expression into a selection. */
internal class ExpressionCellView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : AppCompatTextView(context, attrs) {
    private var bindingRevision = 0L
    private var gestureRevision = -1L
    private var gesturePending = false
    private val clearGesture = Runnable { gesturePending = false }
    private var artworkKey: String? = null
    private var artwork: Bitmap? = null
    private var artworkRequest: Closeable? = null
    private val artworkPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val artworkBounds = RectF()

    fun bindExpression(entry: EmojiEntry?) {
        // Recycling within a single list can reuse both its revision and the row position.
        cancelPendingInputEvents()
        artworkRequest?.close()
        artworkRequest = null
        artworkKey = entry?.artworkKey
        artwork = null
        text = if (artworkKey == null) entry?.value.orEmpty() else context.getString(R.string.expression_image_loading)
        if (isAttachedToWindow) requestArtwork()
        invalidate()
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        bindingRevision++
        isPressed = false
    }

    private fun requestArtwork() {
        val key = artworkKey ?: return
        if (artwork != null) return
        val reference = WeakReference(this)
        artworkRequest = EmojiArtwork.load(context, key) { bitmap ->
            val view = reference.get()
            if (view != null && view.artworkKey == key && view.isAttachedToWindow) {
                view.artwork = bitmap
                view.text = if (bitmap == null) view.context.getString(R.string.expression_image_unavailable) else ""
                view.invalidate()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bitmap = artwork ?: return
        // Compound padding includes the favorite marker on its resolved (LTR or RTL) side.
        val availableWidth = width - compoundPaddingLeft - compoundPaddingRight
        val availableHeight = height - compoundPaddingTop - compoundPaddingBottom
        val size = minOf(32 * resources.displayMetrics.density, availableWidth.toFloat(), availableHeight.toFloat())
        if (size <= 0f) return
        val left = compoundPaddingLeft + (availableWidth - size) / 2
        val top = compoundPaddingTop + (availableHeight - size) / 2
        artworkBounds.set(left, top, left + size, top + size)
        canvas.drawBitmap(bitmap, null, artworkBounds, artworkPaint)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestArtwork()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(clearGesture)
        gesturePending = false
        artworkRequest?.close()
        artworkRequest = null
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            removeCallbacks(clearGesture)
            gestureRevision = bindingRevision
            gesturePending = true
        } else if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.isCancelledRelease) {
            gesturePending = false
            return event.dispatchAsCancel { super.dispatchTouchEvent(it) }
        }
        val handled = super.dispatchTouchEvent(event)
        // View can post its click from ACTION_UP. Keep the revision until
        // that click has had a chance to run, including across a row rebind.
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (!isAttachedToWindow || !post(clearGesture)) gesturePending = false
        }
        return handled
    }

    override fun performClick(): Boolean {
        if (gesturePending && gestureRevision != bindingRevision) return false
        gesturePending = false
        return super.performClick()
    }

    override fun performLongClick(): Boolean =
        (!gesturePending || gestureRevision == bindingRevision) && super.performLongClick()
}
