package dev.zeroinput.ime

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.EngineCapability
import dev.zeroinput.engine.api.EngineDescriptor
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PageDirection
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CandidateViewportResetTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun cancellingTheStripDropsItsQueuedPageButAllowsAFreshRequest() = checkCancelledPage(false)

    @Test fun cancellingTheGridDropsItsQueuedPageButAllowsAFreshRequest() = checkCancelledPage(true)

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledStripReleaseDropsEdgePaging() = checkInterruptedScroll(expanded = false)

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledGridReleaseDropsEdgePaging() = checkInterruptedScroll(expanded = true)

    @androidx.annotation.RequiresApi(33)
    private fun checkInterruptedScroll(expanded: Boolean) = withPanel { panel ->
        val requests = mutableListOf<PageDirection>()
        val before = state("ni")
        onMain {
            panel.onCandidatePageChanged = { requests += it }
            panel.renderSession(before.copy(snapshot = before.snapshot.copy(hasNextPage = true)))
            if (expanded) panel.setCandidatesExpanded(true)
        }
        instrumentation.waitForIdleSync()
        for (flagged in listOf(true, false)) {
            onMain {
                val viewport = if (expanded) grid(panel) else strip(panel)
                val now = SystemClock.uptimeMillis()
                fun send(action: Int) {
                    val event = MotionEvent.obtain(now, now, action, viewport.width / 2f, viewport.height / 2f, 0)
                    try { viewport.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                requests.clear()
                send(MotionEvent.ACTION_DOWN)
                // Reach the edge and cancel before the posted page request runs.
                if (expanded) viewport.scrollBy(0, 100_000) else viewport.scrollBy(100_000, 0)
                if (flagged) viewport.dispatchCancelledLift() else send(MotionEvent.ACTION_CANCEL)
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertTrue("Cancelled paging reached the controller", requests.isEmpty())
                val viewport = if (expanded) grid(panel) else strip(panel)
                assertTrue(viewport.performAccessibilityAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD.id, null))
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertEquals(listOf(PageDirection.NEXT), requests)
                if (expanded) grid(panel).scrollBy(0, -100_000) else strip(panel).scrollTo(0, 0)
            }
        }
    }

    private fun checkCancelledPage(expanded: Boolean) = withPanel { panel ->
        val requests = mutableListOf<PageDirection>()
        val before = state("ni")
        onMain {
            panel.onCandidatePageChanged = { requests += it }
            panel.renderSession(before.copy(snapshot = before.snapshot.copy(hasPreviousPage = true)))
            if (expanded) panel.setCandidatesExpanded(true)
        }
        instrumentation.waitForIdleSync()
        fun previousPage() {
            val viewport = if (expanded) grid(panel) else strip(panel)
            assertTrue(viewport.performAccessibilityAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD.id, null))
        }
        onMain {
            previousPage()
            panel.cancelPendingGestures()
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertTrue(requests.isEmpty())
            previousPage()
        }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(listOf(PageDirection.PREVIOUS), requests) }
    }

    @Test fun retypingTheSameInputCanPrefetchAgainInTheStrip() = checkRepeatedPrefetch(expanded = false)

    @Test fun retypingTheSameInputCanPrefetchAgainInTheGrid() = checkRepeatedPrefetch(expanded = true)

    private fun checkRepeatedPrefetch(expanded: Boolean) = withPanel { panel ->
        val requests = java.util.concurrent.LinkedBlockingQueue<PageDirection>()
        val first = InputSessionState(snapshot = EngineSnapshot("ni", "ni",
            listOf(Candidate("fixture", "你")), hasNextPage = true))
        onMain {
            panel.onCandidatePageChanged = { requests.add(it) }
            panel.renderSession(first)
            if (expanded) panel.setCandidatesExpanded(true)
        }
        repeat(2) { round ->
            if (round > 0) {
                onMain { panel.renderSession(state("nin")) }
                instrumentation.waitForIdleSync()
                onMain { panel.renderSession(first) }
            }
            assertEquals("Expected a request for input round $round", PageDirection.NEXT,
                requests.poll(3, java.util.concurrent.TimeUnit.SECONDS))
            onMain { panel.renderSession(first) }
            instrumentation.waitForIdleSync()
            assertTrue("An identical refresh must not request another page", requests.isEmpty())
        }
    }

    @Test fun resettingCandidatesDoesNotMoveKeyboardFocus() = withPanel { panel ->
        lateinit var tools: View
        onMain { panel.renderSession(state("n")) }
        instrumentation.waitForIdleSync()
        onMain {
            tools = descendants(panel).first { it.isShown && it.contentDescription ==
                panel.context.getString(dev.zeroinput.ime.ui.R.string.keyboard_tools) }
            tools.isFocusableInTouchMode = true
            assertTrue(tools.requestFocus())
            panel.renderSession(state("ni"))
            assertTrue("Resetting the viewport must not focus a candidate", tools.isFocused)
        }
        instrumentation.waitForIdleSync()
        onMain { assertTrue("Resetting the viewport must not focus a candidate", tools.isFocused) }
    }

    @Test fun newInputCancelsHorizontalFlingAndStaysAtFirstCandidate() = withPanel { panel ->
        onMain { panel.renderSession(state("n")) }
        instrumentation.waitForIdleSync()
        onMain {
            val strip = strip(panel)
            strip.scrollTo(400, 0)
            assertTrue(strip.scrollX > 0)
            strip.fling(5000)
            panel.renderSession(state("ni"))
        }
        // Observe animation frames after the render, not only the immediate scrollTo.
        SystemClock.sleep(400)
        instrumentation.waitForIdleSync()
        onMain { assertEquals(0, strip(panel).scrollX) }
    }

    @Test fun newDigitsStopPreviousReadingFling() = withPanel { panel ->
        onMain {
            panel.renderActiveLayout(ChineseKeyboardLayout.NINE_KEY)
            panel.renderSession(nineKeyState("6"))
        }
        instrumentation.waitForIdleSync()
        onMain {
            val column = readings(panel)
            column.scrollTo(0, 300)
            val position = column.scrollY
            assertTrue(position > 0)
            panel.renderSession(nineKeyState("6"))
            assertEquals(position, column.scrollY)
            column.fling(5000)
            panel.renderSession(nineKeyState("64"))
        }
        SystemClock.sleep(400)
        instrumentation.waitForIdleSync()
        onMain { assertEquals(0, readings(panel).scrollY) }
    }

    @Test fun cancellingGesturesStopsBothFlingsAtTheirCurrentPositions() = withPanel { panel ->
        onMain {
            panel.renderActiveLayout(ChineseKeyboardLayout.NINE_KEY)
            panel.renderSession(nineKeyState("6"))
        }
        instrumentation.waitForIdleSync()
        onMain {
            readings(panel).apply { scrollTo(0, 300); fling(5000) }
            strip(panel).apply { scrollTo(400, 0); fling(5000) }
            panel.cancelPendingGestures()
        }
        SystemClock.sleep(400)
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(300, readings(panel).scrollY)
            assertEquals(400, strip(panel).scrollX)
        }
    }

    @Test fun firstTapAfterNewDigitsSelectsTheReadingAndCandidateWithoutWaiting() = withPanel { panel ->
        val selected = mutableListOf<String>()
        onMain {
            panel.renderActiveLayout(ChineseKeyboardLayout.NINE_KEY)
            panel.renderSession(nineKeyState("6"))
            panel.onReadingSelected = { selected += "reading:$it" }
            panel.onCandidateSelected = { _, id -> selected += id }
        }
        instrumentation.waitForIdleSync()
        // Reproduce a pause between keys followed by a tap in the first frame.
        SystemClock.sleep(300)
        onMain {
            panel.renderSession(nineKeyState("64"))
            tapFirstItem(readings(panel))
            tapFirstItem(strip(panel))
            assertEquals(listOf("reading:0", "64:0"), selected)
        }
    }

    private fun tapFirstItem(viewport: ViewGroup) {
        val first = (viewport.getChildAt(0) as ViewGroup).getChildAt(0)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, first.width / 2f, first.height / 2f, 0)
            try { viewport.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    private fun nineKeyState(raw: String): InputSessionState {
        val state = state(raw)
        val choices = listOf("ni", "mi", "nin", "min", "ning", "ming", "nian", "mian",
            "niao", "miao", "nie", "mie", "niu", "miu")
        return state.copy(snapshot = state.snapshot.copy(readings = choices),
            engineDescriptor = EngineDescriptor("fixture", "Fixture", "1", setOf(InputLanguage.CHINESE),
                capabilities = setOf(EngineCapability.NINE_KEY_PINYIN)))
    }

    private fun readings(panel: ZeroInputView) = descendants(panel).filterIsInstance<ScrollView>().single { it.isShown }

    @Test fun newExpandedInputKeepsResetThroughRefreshBeforeLayout() = withPanel { panel ->
        onMain {
            panel.renderSession(state("n"))
            panel.setCandidatesExpanded(true)
        }
        instrumentation.waitForIdleSync()
        onMain { grid(panel).scrollBy(0, 500) }
        onMain {
            val manager = grid(panel).layoutManager as GridLayoutManager
            assertTrue(manager.findFirstVisibleItemPosition() > 0)
            panel.renderSession(state("ni"))
            val update = state("ni").snapshot
            // A second delivery can arrive before RecyclerView lays out the new input.
            panel.renderSession(InputSessionState(snapshot = update.copy(
                candidates = listOf(Candidate("ni:extra", "新增")) + update.candidates,
            )))
        }
        instrumentation.waitForIdleSync()
        onMain { assertAtStart(grid(panel)) }
    }

    @Test fun compositionChangeResetsBothViewportsEvenWhenRawInputIsUnchanged() = withPanel { panel ->
        onMain { panel.renderSession(state("nihao")) }
        instrumentation.waitForIdleSync()
        onMain {
            strip(panel).scrollTo(400, 0)
            assertTrue(strip(panel).scrollX > 0)
            panel.renderSession(state("nihao").let { it.copy(snapshot = it.snapshot.copy(composition = "ni hao")) })
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(0, strip(panel).scrollX)
            panel.setCandidatesExpanded(true)
        }
        instrumentation.waitForIdleSync()
        onMain {
            val grid = grid(panel)
            grid.scrollBy(0, 500)
            assertTrue((grid.layoutManager as GridLayoutManager).findFirstVisibleItemPosition() > 0)
            assertTrue(grid.fling(0, 2500))
            panel.renderSession(state("nihao"))
            assertEquals(RecyclerView.SCROLL_STATE_IDLE, grid.scrollState)
        }
        instrumentation.waitForIdleSync()
        onMain { assertAtStart(grid(panel)) }
    }

    @Test fun sameInputAppendPreservesExpandedPositionAndReopeningStartsAtFirstCandidate() = withPanel { panel ->
        onMain {
            panel.renderSession(state("ni"))
            panel.setCandidatesExpanded(true)
        }
        instrumentation.waitForIdleSync()
        var position = -1
        var offset = 0
        onMain {
            val grid = grid(panel)
            grid.scrollBy(0, 500)
            val manager = grid.layoutManager as GridLayoutManager
            position = manager.findFirstVisibleItemPosition()
            offset = checkNotNull(manager.findViewByPosition(position)).top
            assertTrue(position > 0)
            val snapshot = state("ni").snapshot
            panel.renderSession(InputSessionState(snapshot = snapshot.copy(
                candidates = snapshot.candidates + Candidate("ni:extra", "新增"),
            )))
        }
        instrumentation.waitForIdleSync()
        onMain {
            val manager = grid(panel).layoutManager as GridLayoutManager
            assertEquals(position, manager.findFirstVisibleItemPosition())
            assertEquals(offset, checkNotNull(manager.findViewByPosition(position)).top)
            panel.setCandidatesExpanded(false)
            panel.setCandidatesExpanded(true)
        }
        instrumentation.waitForIdleSync()
        onMain { assertAtStart(grid(panel)) }
    }

    private fun state(input: String) = InputSessionState(snapshot = EngineSnapshot(input, input,
        List(48) { Candidate("$input:$it", "公开候选$it") }))

    private fun strip(panel: ZeroInputView) = descendants(panel).filterIsInstance<HorizontalScrollView>().single { it.isShown }
    private fun grid(panel: ZeroInputView) = descendants(panel).filterIsInstance<RecyclerView>().single { it.isShown }

    private fun assertAtStart(grid: RecyclerView) {
        val manager = grid.layoutManager as GridLayoutManager
        assertEquals(0, manager.findFirstVisibleItemPosition())
        assertEquals(0, checkNotNull(manager.findViewByPosition(0)).top)
    }

    private fun withPanel(test: (ZeroInputView) -> Unit) {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext,
            KeyboardPreviewFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        try {
            instrumentation.waitForIdleSync()
            onMain {
                activity.keyboard.layoutParams = activity.keyboard.layoutParams.apply {
                    width = (360 * activity.resources.displayMetrics.density).toInt()
                }
            }
            test(activity.keyboard)
        } finally { onMain { activity.keyboard.release(); activity.finish() } }
    }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
