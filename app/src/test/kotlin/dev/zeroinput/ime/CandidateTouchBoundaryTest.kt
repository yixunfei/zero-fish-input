package dev.zeroinput.ime

import android.app.Activity
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.ime.ui.CandidateStripView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CandidateTouchBoundaryTest {
    @Test fun releaseOutsideCandidateDoesNotSelectEvenWithoutMoveEvent() = withCandidate { item, send ->
        send(MotionEvent.ACTION_DOWN, item.width / 2f)
        send(MotionEvent.ACTION_UP, item.width + 10f)
    }

    @Test fun batchedMovementOutsideAndBackDoesNotSelectTheCandidate() = withCandidate { item, send ->
        send(MotionEvent.ACTION_DOWN, item.width / 2f)
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_MOVE, item.width + 10f, item.height / 2f, 0)
        try {
            event.addBatch(now + 1, item.width / 2f, item.height / 2f, 1f, 1f, 0)
            assertEquals(1, event.historySize)
            item.dispatchTouchEvent(event)
        } finally { event.recycle() }
        send(MotionEvent.ACTION_UP, item.width / 2f)
    }

    @Test fun cancellingPendingInputDiscardsThePressEvenIfTheSameWordRemains() = withCandidate { item, send ->
        send(MotionEvent.ACTION_DOWN, item.width / 2f)
        item.cancelPendingInputEvents()
        send(MotionEvent.ACTION_UP, item.width / 2f)
    }

    @Test fun losingWindowFocusRetiresTheOldCandidatePress() = withCandidate { item, send ->
        send(MotionEvent.ACTION_DOWN, item.width / 2f)
        item.onWindowFocusChanged(false)
        item.onWindowFocusChanged(true)
        send(MotionEvent.ACTION_UP, item.width / 2f)
    }

    @Test fun oversizedMovementBatchCancelsCandidateEvenIfAllPointsAreInside() = withCandidate { item, send ->
        val x = item.width / 2f
        val y = item.height / 2f
        send(MotionEvent.ACTION_DOWN, x)
        val now = SystemClock.uptimeMillis()
        val move = MotionEvent.obtain(now, now, MotionEvent.ACTION_MOVE, x, y, 0)
        try {
            repeat(33) { move.addBatch(now + it + 1, x, y, 1f, 1f, 0) }
            assertEquals(33, move.historySize)
            item.dispatchTouchEvent(move)
        } finally { move.recycle() }
        send(MotionEvent.ACTION_UP, x)
    }

    @Test fun hidingAndRestoringTheCandidateRowCannotResumeItsPress() = withCandidate { item, send ->
        send(MotionEvent.ACTION_DOWN, item.width / 2f)
        val row = item.parent as View
        row.visibility = View.GONE
        row.visibility = View.VISIBLE
        send(MotionEvent.ACTION_UP, item.width / 2f)
    }

    @Test fun interruptedTouchWithoutReleaseStillAllowsFirstNonTouchClick() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
        try {
            val interrupts: List<(View) -> Unit> = listOf(
                { it.cancelPendingInputEvents() },
                { it.onWindowFocusChanged(false) },
                { (it.parent as View).visibility = View.GONE },
            )
            for (interrupt in interrupts) {
                val strip = CandidateStripView(activity)
                activity.setContentView(strip)
                strip.render(EngineSnapshot("ni", "ni", listOf(Candidate("fixture", "你"))))
                strip.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY))
                strip.layout(0, 0, 400, 120)
                var selections = 0
                strip.onCandidateSelected = { selections++ }
                val item = descendants(strip).filterIsInstance<TextView>().single { it.text.toString() == "你" }
                sendTouch(item, MotionEvent.ACTION_DOWN)
                interrupt(item)
                // No ACTION_UP/ACTION_CANCEL arrives: TalkBack or hardware keyboard click must work on the first try.
                item.performClick()
                assertEquals(1, selections)
            }
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test fun nonTouchClickWhileTouchStreamIsStillPendingRejectsChangedBinding() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
        try {
            val strip = CandidateStripView(activity)
            activity.setContentView(strip)
            strip.render(EngineSnapshot("ni", "ni", listOf(Candidate("first", "你"))))
            strip.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY))
            strip.layout(0, 0, 400, 120)
            val selected = mutableListOf<String>()
            strip.onCandidateSelected = { index -> selected += index.toString() }
            val item = descendants(strip).filterIsInstance<TextView>().single { it.text.toString() == "你" }
            sendTouch(item, MotionEvent.ACTION_DOWN)
            strip.render(EngineSnapshot("hao", "hao", listOf(Candidate("second", "好"))))
            item.performClick()
            assertEquals(emptyList<String>(), selected)
        } finally {
            owner.pause().stop().destroy()
        }
    }

    private fun sendTouch(item: View, action: Int, x: Float = item.width / 2f) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, item.height / 2f, 0)
        try { item.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun withCandidate(interrupt: (View, (Int, Float) -> Unit) -> Unit) {
        val owner = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = owner.get().apply { setTheme(R.style.Theme_ZeroInput) }
        val strip = CandidateStripView(activity)
        activity.setContentView(strip)
        strip.render(EngineSnapshot("ni", "ni", listOf(Candidate("fixture", "你"))))
        strip.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(120, View.MeasureSpec.EXACTLY))
        strip.layout(0, 0, 400, 120)
        var selections = 0
        strip.onCandidateSelected = { selections++ }
        val item = descendants(strip).filterIsInstance<TextView>().single { it.text.toString() == "你" }
        val now = SystemClock.uptimeMillis()
        fun touch(action: Int, x: Float) {
            val event = MotionEvent.obtain(now, now, action, x, item.height / 2f, 0)
            try { item.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        try {
            interrupt(item, ::touch)
            assertEquals(0, selections)
            touch(MotionEvent.ACTION_DOWN, item.width / 2f)
            touch(MotionEvent.ACTION_UP, item.width / 2f)
            assertEquals(1, selections)
        } finally { owner.pause().stop().destroy() }
    }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
