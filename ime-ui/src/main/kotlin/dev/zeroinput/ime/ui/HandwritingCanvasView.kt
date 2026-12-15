package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.DashPathEffect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors

/** Session-only touch strokes. Coordinates are normalized before leaving the UI. */
internal class HandwritingCanvasView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var onChanged: (List<FloatArray>) -> Unit = {}
    private val strokes = ArrayList<FloatArray>()
    private val current = FloatArray(MAX_POINTS * 2)
    private val removalCosts = FloatArray((MAX_POINTS - 1) / 2)
    private var currentSize = 0
    private var activePointer = MotionEvent.INVALID_POINTER_ID
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, Color.BLACK)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = resources.displayMetrics.density * 4f
    }
    private val boundary = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutline, Color.GRAY)
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 1.5f
    }
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutlineVariant, Color.GRAY)
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
        pathEffect = DashPathEffect(floatArrayOf(resources.displayMetrics.density * 4f, resources.displayMetrics.density * 4f), 0f)
    }
    private val path = Path()

    init {
        isSaveEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        setBackgroundColor(MaterialColors.getColor(context, com.google.android.material.R.attr.colorSurface, Color.WHITE))
        contentDescription = context.getString(R.string.handwriting_canvas)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawGuides(canvas)
        strokes.forEach { drawStroke(canvas, it, it.size) }
        if (currentSize > 0) drawStroke(canvas, current, currentSize)
    }

    private fun drawGuides(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        val inset = boundary.strokeWidth
        val right = width.toFloat() - inset
        val bottom = height.toFloat() - inset
        canvas.drawRoundRect(inset, inset, right, bottom, dp(8f), dp(8f), boundary)
        canvas.drawLine(width / 2f, inset, width / 2f, bottom, guide)
        canvas.drawLine(inset, height / 2f, right, height / 2f, guide)
    }

    private fun drawStroke(canvas: Canvas, points: FloatArray, size: Int) {
        val extent = maxOf(width, height)
        path.reset()
        path.moveTo(points[0] * extent, points[1] * extent)
        if (size == 2) path.lineTo(points[0] * extent + 0.1f, points[1] * extent)
        var index = 2
        while (index < size) {
            path.lineTo(points[index] * extent, points[index + 1] * extent)
            index += 2
        }
        canvas.drawPath(path, ink)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width == 0 || height == 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (strokes.size >= MAX_STROKES) return false
                clearCurrent()
                activePointer = event.getPointerId(0)
                addPoint(event.x, event.y)
                // Starting a new stroke revokes previous candidates before this stroke ends.
                onChanged(emptyList())
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val pointer = event.findPointerIndex(activePointer)
                if (pointer < 0 || currentSize == 0) return true
                addSamples(event, pointer)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pointer = event.actionIndex
                if (event.getPointerId(pointer) != activePointer) return true
                if (android.os.Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0) {
                    cancelStroke()
                    return true
                }
                addSamples(event, pointer)
                if (currentSize > 0) strokes.add(current.copyOf(currentSize))
                clearCurrent()
                notifyStrokes()
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelStroke()
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> return true
            else -> return false
        }
        invalidate()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun addSamples(event: MotionEvent, pointer: Int) {
        for (index in 0 until event.historySize) {
            addPoint(event.getHistoricalX(pointer, index), event.getHistoricalY(pointer, index))
        }
        addPoint(event.getX(pointer), event.getY(pointer))
    }

    private fun addPoint(x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite()) return
        // Both axes use the same physical scale on wide, floating and one-handed surfaces.
        val extent = maxOf(width, height).toFloat()
        val normalizedX = x.coerceIn(0f, width.toFloat()) / extent
        val normalizedY = y.coerceIn(0f, height.toFloat()) / extent
        if (currentSize >= 2 && kotlin.math.abs(current[currentSize - 2] - normalizedX) < 0.002f &&
            kotlin.math.abs(current[currentSize - 1] - normalizedY) < 0.002f) return
        if (currentSize == current.size) compactCurrent()
        current[currentSize++] = normalizedX
        current[currentSize++] = normalizedY
    }

    fun snapshot(): List<FloatArray> = strokes.map(FloatArray::clone)
    fun hasStrokes(): Boolean = strokes.isNotEmpty() || currentSize > 0

    fun retry() {
        if (activePointer == MotionEvent.INVALID_POINTER_ID && strokes.isNotEmpty()) notifyStrokes()
    }

    private fun compactCurrent() {
        // Only odd interior points compete. Their neighbors always survive this pass,
        // so removing one cannot change another's cost or remove an endpoint.
        val drop = MAX_POINTS - COMPACT_TARGET_POINTS
        for (i in removalCosts.indices) removalCosts[i] = costAt(i * 4 + 2)
        removalCosts.sort()
        val cutoff = removalCosts[drop - 1]
        var ties = drop - removalCosts.indexOfFirst { it == cutoff }
        removalCosts.fill(0f)
        var target = 0
        for (source in 0 until currentSize step 2) {
            if (source % 4 == 2 && source + 2 < currentSize) {
                val cost = costAt(source)
                if (cost < cutoff) continue
                if (cost == cutoff && ties > 0) {
                    ties--
                    continue
                }
            }
            current[target++] = current[source]
            current[target++] = current[source + 1]
        }
        current.fill(0f, target, currentSize)
        currentSize = target
    }

    private fun costAt(offset: Int) = pointRemovalCost(
        current[offset - 2], current[offset - 1], current[offset], current[offset + 1],
        current[offset + 2], current[offset + 3],
    )

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun notifyStrokes() {
        val copied = snapshot()
        try { onChanged(copied) } finally { copied.forEach { it.fill(0f) } }
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        cancelStroke()
    }

    private fun cancelStroke(): Boolean {
        if (activePointer == MotionEvent.INVALID_POINTER_ID) return false
        clearCurrent()
        notifyStrokes()
        invalidate()
        return true
    }

    fun undo(): Boolean {
        // A second finger can press Delete before the writing finger lifts.
        if (cancelStroke()) return true
        if (strokes.isEmpty()) return false
        strokes.removeAt(strokes.lastIndex).fill(0f)
        path.reset()
        notifyStrokes()
        invalidate()
        return true
    }

    fun clear() {
        strokes.forEach { it.fill(0f) }
        strokes.clear()
        clearCurrent()
        onChanged(emptyList())
        invalidate()
    }

    private fun clearCurrent() {
        if (activePointer != MotionEvent.INVALID_POINTER_ID) parent?.requestDisallowInterceptTouchEvent(false)
        current.fill(0f)
        currentSize = 0
        activePointer = MotionEvent.INVALID_POINTER_ID
        path.reset()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) clear()
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val MAX_STROKES = 48
        const val MAX_POINTS = 512
        const val COMPACT_TARGET_POINTS = MAX_POINTS * 3 / 4
    }
}
