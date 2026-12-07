package dev.zeroinput.ime

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class HandwritingCanvasTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun liftingTheWritingFingerCommitsOneStrokeWhileAnotherFingerRemains() = withCanvas { panel, canvas ->
        var callbacks = 0
        panel.onHandwritingStrokesChanged = { strokes ->
            if (strokes.isNotEmpty()) {
                callbacks++
                assertEquals(1, strokes.size)
                assertEquals(.5f, strokes.single()[2], .0001f)
            }
        }
        canvas.layout(0, 0, 400, 200)
        val time = SystemClock.uptimeMillis()
        fun event(action: Int, vararg ids: Int) {
            val properties = Array(ids.size) { index -> MotionEvent.PointerProperties().apply { id = ids[index] } }
            val coordinates = Array(ids.size) { index -> MotionEvent.PointerCoords().apply {
                x = if (ids[index] == 0) 200f else 300f
                y = 100f
            } }
            val touch = MotionEvent.obtain(time, time, action, ids.size, properties, coordinates, 0, 0, 1f, 1f, 0, 0,
                android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { canvas.dispatchTouchEvent(touch) } finally { touch.recycle() }
        }
        touch(canvas, MotionEvent.ACTION_DOWN, 100f, 50f)
        event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 0, 1)
        event(MotionEvent.ACTION_POINTER_UP, 0, 1)
        event(MotionEvent.ACTION_UP, 1)
        assertEquals(1, callbacks)
    }

    @Test fun rectangularSurfacePreservesPhysicalAspectAndNewStrokeInvalidatesOldCandidates() = withCanvas { panel, canvas ->
        val callbacks = ArrayList<List<FloatArray>>()
        panel.onHandwritingStrokesChanged = { values -> callbacks.add(values.map(FloatArray::clone)) }
        canvas.layout(0, 0, 400, 200)
        touch(canvas, MotionEvent.ACTION_DOWN, 100f, 50f)
        touch(canvas, MotionEvent.ACTION_UP, 200f, 150f)
        val points = callbacks.last().single()
        assertEquals(points[2] - points[0], points[3] - points[1], .0001f)
        panel.renderHandwritingCandidates(listOf("中"))
        assertTrue(panel.containsHandwritingCandidate("中"))
        touch(canvas, MotionEvent.ACTION_DOWN, 250f, 80f)
        assertTrue(callbacks.last().isEmpty())
        assertFalse(panel.containsHandwritingCandidate("中"))
        touch(canvas, MotionEvent.ACTION_CANCEL, 250f, 80f)
        assertEquals(1, callbacks.last().size)
        callbacks.flatten().forEach { it.fill(0f) }
    }

    @Test fun longStrokeKeepsItsEndpointAndCallbackBuffersAreWiped() = withCanvas { panel, canvas ->
        var lastCopy: List<FloatArray> = emptyList()
        var delivered: List<FloatArray> = emptyList()
        panel.onHandwritingStrokesChanged = { values ->
            lastCopy.forEach { it.fill(0f) }
            lastCopy = values.map(FloatArray::clone)
            delivered = values
        }
        canvas.layout(0, 0, 400, 200)
        touch(canvas, MotionEvent.ACTION_DOWN, 0f, 10f)
        repeat(700) { index -> touch(canvas, MotionEvent.ACTION_MOVE, (index % 300).toFloat(), (index % 100).toFloat()) }
        touch(canvas, MotionEvent.ACTION_UP, 380f, 170f)
        val points = lastCopy.single()
        assertTrue(points.size <= 1024)
        assertEquals(.95f, points[points.size - 2], .0001f)
        assertEquals(.425f, points.last(), .0001f)
        assertTrue(delivered.single().all { it == 0f })
        canvas.layout(0, 0, 300, 200)
        assertTrue(lastCopy.isEmpty())
    }

    @Test fun fullScreenToggleExpandsTheWritingSurfaceAndCanBeReversed() = withCanvas { panel, _ ->
        val toggle = descendants(panel).first { it.contentDescription == panel.context.getString(UiR.string.handwriting_fullscreen) }
        val compactHeight = panel.height
        toggle.performClick()
        remeasure(panel)
        assertEquals(panel.context.getString(UiR.string.handwriting_exit_fullscreen), toggle.contentDescription)
        assertTrue("Fullscreen must actually enlarge the panel", panel.height > compactHeight)
        toggle.performClick()
        remeasure(panel)
        assertEquals(panel.context.getString(UiR.string.handwriting_fullscreen), toggle.contentDescription)
    }

    @Test fun onlyMissingResourcesOpenManagementAndRetryKeepsTheSameStroke() = withCanvas { panel, canvas ->
        val requests = mutableListOf<List<Float>>()
        var opened = 0
        panel.onHandwritingResourcesRequested = { opened++ }
        panel.onHandwritingStrokesChanged = { strokes -> strokes.firstOrNull()?.let { requests += it.toList() } }
        panel.renderHandwritingFailure(resourceUnavailable = true)
        fun visible(label: Int) = descendants(panel).filterIsInstance<TextView>().firstOrNull {
            it.isShown && it.text.toString() == panel.context.getString(label)
        }
        assertTrue(checkNotNull(visible(UiR.string.handwriting_manage_resources)).performClick())
        assertEquals(1, opened)
        assertTrue(requests.isEmpty())

        canvas.layout(0, 0, 400, 200)
        touch(canvas, MotionEvent.ACTION_DOWN, 100f, 50f)
        touch(canvas, MotionEvent.ACTION_UP, 200f, 100f)
        panel.renderHandwritingCandidates(emptyList())
        assertTrue(visible(UiR.string.handwriting_no_match) != null)
        assertTrue(visible(UiR.string.handwriting_retry) == null)

        panel.renderHandwritingFailure(resourceUnavailable = false)
        val retry = checkNotNull(visible(UiR.string.handwriting_retry))
        assertTrue(visible(UiR.string.handwriting_manage_resources) == null)
        assertTrue(retry.performClick())
        assertEquals(2, requests.size)
        assertEquals(requests.first(), requests.last())
        assertTrue(visible(UiR.string.handwriting_retry) == null)
        assertTrue(panel.navigateBack())
        assertFalse(panel.isHandwritingOpen)
    }

    private fun withCanvas(block: (ZeroInputView, View) -> Unit) {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        try {
            instrumentation.runOnMainSync {
                val panel = activity.keyboard
                val open = descendants(panel).first { it.contentDescription == panel.context.getString(UiR.string.handwriting_open) }
                open.performClick()
                assertTrue(panel.isHandwritingOpen)
                val canvas = descendants(panel).first { it.contentDescription == panel.context.getString(UiR.string.handwriting_canvas) }
                block(panel, canvas)
            }
        } finally { instrumentation.runOnMainSync { activity.keyboard.release(); activity.finish() } }
    }

    private fun touch(view: View, action: Int, x: Float, y: Float) {
        val time = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(time, time, action, x, y, 0)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun remeasure(view: View) {
        val density = view.resources.displayMetrics.density
        view.measure(
            View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((view.resources.configuration.screenHeightDp * density).toInt(), View.MeasureSpec.AT_MOST),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
