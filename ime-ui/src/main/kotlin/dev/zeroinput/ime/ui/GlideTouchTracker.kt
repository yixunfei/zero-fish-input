package dev.zeroinput.ime.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.ViewConfiguration
import dev.zeroinput.engine.api.GlideKey
import dev.zeroinput.engine.api.GlideLayout
import dev.zeroinput.engine.api.GlidePoint
import dev.zeroinput.engine.api.GlideRequest
import kotlin.math.hypot

enum class GlideLetterCase { LOWER, INITIAL_CAPITAL, UPPER }

/** Captures one bounded stroke; ordinary taps and independent pointers remain owned by keys. */
internal class GlideTouchTracker(
    private val host: KeyboardPanel,
    private val geometry: () -> List<GlideKey>,
) {
    var layout: GlideLayout? = null
        set(value) { if (field != value) cancel(); field = value }
    var onStarted: () -> Unit = {}
    var onRecognize: (GlideRequest) -> Unit = {}
    private val points = ArrayList<GlidePoint>(GlideRequest.MAX_POINTS)
    private val path = Path()
    private var keys = emptyList<GlideKey>()
    private var startedAt = 0L
    private var originalKey: GlideKey? = null
    private var active = false
    private var swallowing = false
    private var eligible = false
    private val slop = ViewConfiguration.get(host.context).scaledTouchSlop * 2
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = com.google.android.material.color.MaterialColors.getColor(host.context,
            com.google.android.material.R.attr.colorPrimary, android.graphics.Color.BLUE)
        style = Paint.Style.STROKE
        strokeWidth = 3f * host.resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** True consumes the event. The caller cancels its child stream when interception starts. */
    fun touch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(event)
            MotionEvent.ACTION_POINTER_DOWN -> {
                eligible = false
                if (active) { swallowing = true; active = false; points.clear(); host.invalidate() }
            }
            MotionEvent.ACTION_MOVE -> if (eligible) {
                if (!active && event.eventTime - startedAt >= ViewConfiguration.getLongPressTimeout()) {
                    // Leave the original key's long press in charge, even with older batched samples.
                    cancel()
                } else if (!collect(event)) {
                    cancel()
                    swallowing = true
                } else if (active) host.invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { val consumed = active || swallowing; cancel(); return consumed }
            MotionEvent.ACTION_UP -> {
                val consumed = active || swallowing
                if (active && eligible && collect(event)) {
                    val request = layout?.let { GlideRequest(it, points, keys) }
                    cancel()
                    if (request != null) onRecognize(request)
                } else cancel()
                return consumed
            }
        }
        return active || swallowing
    }

    private fun begin(event: MotionEvent) {
        cancel()
        if (layout == null || host.width <= 0 || host.height <= 0) return
        keys = geometry()
        val x = event.x / host.width
        val y = event.y / host.height
        originalKey = keys.firstOrNull { x >= it.left && x < it.right && y >= it.top && y < it.bottom }
        eligible = originalKey != null
        if (eligible) {
            onStarted()
            if (!eligible) return
            startedAt = event.eventTime
            if (!append(event.x, event.y, event.eventTime)) cancel()
        }
    }

    private fun collect(event: MotionEvent): Boolean {
        // A coalesced excursion must cancel the stroke just like a separate MOVE.
        if (event.pointerCount != 1 || event.historySize > 32) return false
        for (index in 0 until event.historySize) {
            if (!append(event.getHistoricalX(index), event.getHistoricalY(index),
                    event.getHistoricalEventTime(index))) return false
        }
        return append(event.x, event.y, event.eventTime)
    }

    private fun append(x: Float, y: Float, time: Long): Boolean {
        val elapsed = time - startedAt
        val nx = x / host.width
        val ny = y / host.height
        if (nx !in 0f..1f || ny !in 0f..1f ||
            elapsed !in (points.lastOrNull()?.elapsedMillis ?: 0L)..GlidePoint.MAX_DURATION_MILLIS) return false
        val first = points.firstOrNull()
        if (!active && first != null && hypot(x - first.x * host.width, y - first.y * host.height) > slop) {
            active = true
        }
        val next = GlidePoint(nx, ny, elapsed)
        if (points.size == GlideRequest.MAX_POINTS) removeRedundantPoint(next)
        points += next
        return true
    }

    /** Keep both endpoints. Prefer dropping dense samples that lie on a straight segment. */
    private fun removeRedundantPoint(next: GlidePoint) {
        var best = Float.POSITIVE_INFINITY
        var remove = 1
        for (index in 1 until points.size) {
            val a = points[index - 1]
            val b = points[index]
            val c = if (index == points.lastIndex) next else points[index + 1]
            val dx = c.x - a.x
            val dy = c.y - a.y
            val span = dx * dx + dy * dy
            val bx = b.x - a.x
            val by = b.y - a.y
            val t = if (span == 0f) 0f else ((bx * dx + by * dy) / span).coerceIn(0f, 1f)
            val ex = bx - dx * t
            val ey = by - dy * t
            // Squared distance to the segment protects turns, including a reversal back to a.
            // A small spacing penalty breaks near-ties on straight runs.
            val cost = ex * ex + ey * ey + span / 1024f
            if (cost < best) {
                best = cost
                remove = index
            }
        }
        points.removeAt(remove)
    }

    fun draw(canvas: Canvas) {
        if (!active || points.isEmpty()) return
        path.rewind()
        points.forEachIndexed { index, point ->
            if (index == 0) path.moveTo(point.x * host.width, point.y * host.height)
            else path.lineTo(point.x * host.width, point.y * host.height)
        }
        canvas.drawPath(path, paint)
    }

    fun cancel() {
        val wasVisible = active && points.isNotEmpty()
        active = false; eligible = false; swallowing = false
        points.clear(); keys = emptyList(); originalKey = null
        if (wasVisible) host.invalidate()
    }
}
