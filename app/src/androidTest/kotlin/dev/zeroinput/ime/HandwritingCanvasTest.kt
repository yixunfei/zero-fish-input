package dev.zeroinput.ime

import android.content.Intent
import android.content.res.Configuration
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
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
        touch(canvas, MotionEvent.ACTION_DOWN, 100f, 50f)
        pointerEvent(canvas, MotionEvent.ACTION_POINTER_DOWN, 0, 1, index = 1)
        pointerEvent(canvas, MotionEvent.ACTION_POINTER_UP, 0, 1)
        pointerEvent(canvas, MotionEvent.ACTION_UP, 1)
        assertEquals(1, callbacks)
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledPointerUpDiscardsOnlyTheWritingPointerAndKeepsCompletedStrokes() = withCanvas { panel, canvas ->
        val sizes = mutableListOf<Int>()
        panel.onHandwritingStrokesChanged = { sizes += it.size }
        drawStroke(canvas)
        touch(canvas, MotionEvent.ACTION_DOWN, 100f, 50f)
        pointerEvent(canvas, MotionEvent.ACTION_POINTER_DOWN, 0, 1, index = 1)
        pointerEvent(canvas, MotionEvent.ACTION_POINTER_UP, 0, 1, flags = MotionEvent.FLAG_CANCELED)
        pointerEvent(canvas, MotionEvent.ACTION_UP, 1)
        assertEquals(listOf(0, 1, 0, 1), sizes)

        touch(canvas, MotionEvent.ACTION_DOWN, 100f, 50f)
        pointerEvent(canvas, MotionEvent.ACTION_POINTER_DOWN, 0, 1, index = 1)
        pointerEvent(canvas, MotionEvent.ACTION_POINTER_UP, 0, 1, index = 1, flags = MotionEvent.FLAG_CANCELED)
        pointerEvent(canvas, MotionEvent.ACTION_UP, 0)
        assertEquals(listOf(0, 1, 0, 1, 0, 2), sizes)

        touch(canvas, MotionEvent.ACTION_DOWN, 100f, 50f)
        pointerEvent(canvas, MotionEvent.ACTION_UP, 0, flags = MotionEvent.FLAG_CANCELED)
        assertEquals(2, sizes.last())
    }

    @Test fun cancellingGesturesRetiresTheUnfinishedStrokeBeforeALateLift() = withCanvas { panel, canvas ->
        val sizes = mutableListOf<Int>()
        panel.onHandwritingStrokesChanged = { sizes += it.size }
        drawStroke(canvas)
        panel.renderHandwritingCandidates(listOf("十"))
        touch(canvas, MotionEvent.ACTION_DOWN, 100f, 50f)
        panel.cancelPendingGestures()
        assertFalse(panel.containsHandwritingCandidate("十"))
        assertEquals(listOf(0, 1, 0, 1), sizes)
        touch(canvas, MotionEvent.ACTION_MOVE, 120f, 60f)
        touch(canvas, MotionEvent.ACTION_UP, 200f, 100f)
        assertEquals(listOf(0, 1, 0, 1), sizes)
        drawStroke(canvas)
        assertEquals(2, sizes.last())
    }

    @Test fun losingFocusDiscardsOnlyTheUnfinishedStrokeAndIgnoresItsLateLift() = withCanvas { panel, canvas ->
        val sizes = mutableListOf<Int>()
        panel.onHandwritingStrokesChanged = { sizes += it.size }
        drawStroke(canvas)
        touch(canvas, MotionEvent.ACTION_DOWN, 100f, 50f)
        panel.dispatchWindowFocusChanged(false)
        panel.dispatchWindowFocusChanged(true)
        touch(canvas, MotionEvent.ACTION_UP, 200f, 100f)
        assertEquals(listOf(0, 1, 0, 1), sizes)
        drawStroke(canvas)
        assertEquals(2, sizes.last())
    }

    @Test fun editorRestartCannotRestoreAnInterruptedStrokeOrItsCandidate() = withCanvas { panel, canvas ->
        var selections = 0
        panel.onHandwritingCandidateSelected = { selections++; CommitTextResult.ACCEPTED }
        drawStroke(canvas)
        panel.renderHandwritingCandidates(listOf("十"))
        val old = candidate(panel)
        touch(canvas, MotionEvent.ACTION_DOWN, 100f, 50f)
        panel.startEditor(dev.zeroinput.ime.core.EditorInputOptions(), restarting = true)
        control(panel, UiR.string.handwriting_open).performClick()
        val sizes = mutableListOf<Int>()
        panel.onHandwritingStrokesChanged = { sizes += it.size }
        touch(canvas, MotionEvent.ACTION_UP, 200f, 100f)
        assertTrue(sizes.isEmpty())
        drawStroke(canvas)
        assertEquals(1, sizes.last())
        panel.renderHandwritingCandidates(listOf("十"))
        old.performClick()
        assertEquals(0, selections)
        candidate(panel).performClick()
        assertEquals(1, selections)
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

    @Test fun denseStrokePreservesEarlyCornersAndReversals() = withCanvas { panel, canvas ->
        canvas.layout(0, 0, 400, 200)
        val turns = listOf(10 to 10, 90 to 10, 20 to 10, 20 to 100, 80 to 100)
        var completed = 0
        panel.onHandwritingStrokesChanged = { strokes ->
            if (strokes.isNotEmpty()) {
                completed++
                val points = strokes.single()
                assertTrue(points.size <= 1024)
                var offset = 0
                for ((x, y) in turns) {
                    while (offset < points.size && (points[offset] != x / 400f || points[offset + 1] != y / 400f)) {
                        offset += 2
                    }
                    assertTrue("An early turn was lost", offset < points.size)
                    offset += 2
                }
                assertEquals(.95f, points[points.size - 2], .0001f)
                assertEquals(.45f, points.last(), .0001f)
            }
        }
        turns.forEachIndexed { index, (x, y) ->
            touch(canvas, if (index == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE, x.toFloat(), y.toFloat())
        }
        repeat(7) { pass ->
            repeat(300) { step ->
                val x = if (pass % 2 == 0) 81 + step else 379 - step
                touch(canvas, MotionEvent.ACTION_MOVE, x.toFloat(), 100f)
            }
        }
        touch(canvas, MotionEvent.ACTION_UP, 380f, 180f)
        assertEquals(1, completed)
    }

    @Test fun equalCostSamplesKeepBothEndsAndLeaveRoomForMoreInk() = withCanvas { panel, canvas ->
        canvas.layout(0, 0, 512, 256)
        var completed = 0
        panel.onHandwritingStrokesChanged = { strokes ->
            if (strokes.isNotEmpty()) {
                completed++
                val points = strokes.single()
                assertEquals(385 * 2, points.size)
                assertEquals(.25f, points.first(), 0f)
                assertEquals(.75f, points[points.size - 4], 0f)
                assertEquals(.5f, points[points.size - 2], 0f)
            }
        }
        touch(canvas, MotionEvent.ACTION_DOWN, 128f, 100f)
        repeat(511) { touch(canvas, MotionEvent.ACTION_MOVE, if (it % 2 == 0) 384f else 128f, 100f) }
        touch(canvas, MotionEvent.ACTION_UP, 256f, 100f)
        assertEquals(1, completed)
    }

    @Test fun liftIncludesBatchedPointsBeforeTheEndpoint() = withCanvas { panel, canvas ->
        canvas.layout(0, 0, 400, 200)
        var completed = 0
        panel.onHandwritingStrokesChanged = { strokes ->
            if (strokes.isNotEmpty()) {
                completed++
                val points = strokes.single()
                val expected = floatArrayOf(.1f, .1f, .8f, .1f, .8f, .4f, .6f, .4f)
                assertEquals(expected.size, points.size)
                expected.indices.forEach { assertEquals(expected[it], points[it], .0001f) }
            }
        }
        touch(canvas, MotionEvent.ACTION_DOWN, 40f, 40f)
        val now = SystemClock.uptimeMillis()
        val lift = MotionEvent.obtain(now, now, MotionEvent.ACTION_MOVE, 320f, 40f, 0)
        try {
            lift.addBatch(now + 5, 320f, 160f, 1f, 1f, 0)
            lift.addBatch(now + 10, 240f, 160f, 1f, 1f, 0)
            lift.action = MotionEvent.ACTION_UP
            assertEquals(2, lift.historySize)
            canvas.dispatchTouchEvent(lift)
        } finally { lift.recycle() }
        assertEquals(1, completed)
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

    @Test fun deletingAnUnfinishedFirstStrokeDoesNotBackspaceTheEditor() = withCanvas { panel, canvas ->
        var edits = 0
        var strokes = 0
        panel.onKeyboardAction = { edits++ }
        panel.onHandwritingStrokesChanged = { strokes = it.size }
        canvas.layout(0, 0, 400, 200)
        touch(canvas, MotionEvent.ACTION_DOWN, 80f, 50f)
        control(panel, UiR.string.handwriting_delete).performClick()
        touch(canvas, MotionEvent.ACTION_UP, 240f, 50f)
        assertEquals(0, edits)
        assertEquals(0, strokes)
        panel.onKeyboardAction = { if (it == KeyboardAction.Backspace) edits++ }
        control(panel, UiR.string.handwriting_delete).performClick()
        assertEquals(1, edits)
    }

    @Test fun undoDuringWritingRestoresOnlyTheCompletedStrokes() = withCanvas { panel, canvas ->
        val sizes = mutableListOf<Int>()
        panel.onHandwritingStrokesChanged = { sizes += it.size }
        drawStroke(canvas)
        touch(canvas, MotionEvent.ACTION_DOWN, 140f, 20f)
        control(panel, UiR.string.handwriting_undo).performClick()
        touch(canvas, MotionEvent.ACTION_UP, 140f, 150f)
        assertEquals(listOf(0, 1, 0, 1), sizes)
        control(panel, UiR.string.handwriting_delete).performClick()
        assertEquals(0, sizes.last())
    }

    @Test fun replacedCandidateCannotCommitEvenIfTheSameCharacterReturns() = withCanvas { panel, canvas ->
        var selections = 0
        panel.onHandwritingCandidateSelected = { selections++; CommitTextResult.ACCEPTED }
        drawStroke(canvas)
        panel.renderHandwritingCandidates(listOf("十"))
        val old = candidate(panel)
        drawStroke(canvas)
        panel.renderHandwritingCandidates(listOf("十"))
        old.performClick()
        assertEquals(0, selections)
        candidate(panel).performClick()
        assertEquals(1, selections)
    }

    @Test fun synchronousPanelRestartDuringSelectionCannotSendSpaceOrEnterToTheNewInput() = withCanvas { panel, canvas ->
        var selections = 0
        var edits = 0
        panel.onKeyboardAction = { edits++ }
        panel.onHandwritingCandidateSelected = {
            selections++
            panel.returnToKeyboard()
            control(panel, UiR.string.handwriting_open).performClick()
            drawStroke(canvas)
            panel.renderHandwritingCandidates(listOf("十"))
            CommitTextResult.ACCEPTED
        }
        drawStroke(canvas)
        panel.renderHandwritingCandidates(listOf("十"))
        for (key in listOf(UiR.string.handwriting_space, UiR.string.handwriting_enter)) {
            control(panel, key).performClick()
            assertTrue(panel.containsHandwritingCandidate("十"))
            assertEquals(0, edits)
        }
        assertEquals(2, selections)
    }

    @Test fun candidateAndEditButtonsCannotReenterTheSameSelection() = withCanvas { panel, canvas ->
        val edits = mutableListOf<KeyboardAction>()
        var selections = 0
        panel.onKeyboardAction = { edits += it }
        panel.onHandwritingCandidateSelected = {
            if (++selections == 1) {
                candidate(panel).performClick()
                control(panel, UiR.string.handwriting_enter).performClick()
                control(panel, UiR.string.handwriting_delete).performClick()
            }
            CommitTextResult.ACCEPTED
        }
        drawStroke(canvas)
        panel.renderHandwritingCandidates(listOf("十"))
        control(panel, UiR.string.handwriting_space).performClick()
        assertEquals(1, selections)
        assertEquals(listOf(KeyboardAction.Space), edits)
        assertFalse(panel.containsHandwritingCandidate("十"))
        control(panel, UiR.string.handwriting_delete).performClick()
        assertEquals(listOf(KeyboardAction.Space, KeyboardAction.Backspace), edits)
    }

    @Test fun cancelledSelectionRetiresUncertainDeliveryButAllowsExplicitRetryAfterRejection() =
        withCanvas { panel, canvas ->
            var selections = 0
            panel.onKeyboardAction = { error("Cancelled selection sent an edit") }
            panel.onHandwritingCandidateSelected = {
                panel.cancelPendingGestures()
                if (++selections == 1) CommitTextResult.REJECTED else CommitTextResult.UNKNOWN
            }
            drawStroke(canvas)
            panel.renderHandwritingCandidates(listOf("十"))
            val item = candidate(panel)
            control(panel, UiR.string.handwriting_enter).performClick()
            assertTrue(panel.containsHandwritingCandidate("十"))
            item.performClick()
            assertFalse(panel.containsHandwritingCandidate("十"))
            item.performClick()
            assertEquals(2, selections)
        }

    @Test fun interruptedAcceptedCharacterCannotSendASuffixOrBeSubmittedAgain() = withCanvas { panel, canvas ->
        var edits = 0
        var selections = 0
        panel.onKeyboardAction = { edits++ }
        for (key in listOf(UiR.string.handwriting_enter, UiR.string.handwriting_space)) {
            drawStroke(canvas)
            panel.renderHandwritingCandidates(listOf("十"))
            val item = candidate(panel)
            panel.onHandwritingCandidateSelected = {
                selections++
                if (key == UiR.string.handwriting_enter) panel.cancelPendingInputEvents()
                else {
                    panel.dispatchWindowFocusChanged(false)
                    panel.dispatchWindowFocusChanged(true)
                }
                CommitTextResult.ACCEPTED
            }
            control(panel, key).performClick()
            assertFalse(panel.containsHandwritingCandidate("十"))
            item.performClick()
        }
        assertEquals(2, selections)
        assertEquals(0, edits)
    }

    @Test fun focusLossCancelsAPostedDelete() {
        var edits = 0
        withCanvas(afterIdle = { assertEquals(0, edits) }) { panel, _ ->
            panel.onKeyboardAction = { edits++ }
            remeasure(panel)
            val delete = control(panel, UiR.string.handwriting_delete)
            touch(delete, MotionEvent.ACTION_DOWN, 16f, 16f)
            touch(delete, MotionEvent.ACTION_UP, 16f, 16f)
            panel.dispatchWindowFocusChanged(false)
            panel.dispatchWindowFocusChanged(true)
        }
    }

    @Test fun closedPanelCannotDeleteOrSubmitThroughOldControls() = withCanvas { panel, _ ->
        var edits = 0
        panel.onKeyboardAction = { edits++ }
        val controls = listOf(UiR.string.handwriting_space, UiR.string.handwriting_enter,
            UiR.string.handwriting_delete).map { control(panel, it) }
        panel.returnToKeyboard()
        controls.forEach { it.performClick() }
        assertEquals(0, edits)
    }

    @Test fun postedDeleteCannotReachTheEditorAfterClosingAndReopeningHandwriting() {
        var edits = 0
        withCanvas(afterIdle = { assertEquals(0, edits) }) { panel, canvas ->
            panel.onKeyboardAction = { edits++ }
            remeasure(panel)
            val delete = control(panel, UiR.string.handwriting_delete)
            assertTrue(delete.width > 0 && delete.height > 0)
            touch(delete, MotionEvent.ACTION_DOWN, 16f, 16f)
            touch(delete, MotionEvent.ACTION_UP, 16f, 16f)
            assertEquals(0, edits)
            panel.returnToKeyboard()
            control(panel, UiR.string.handwriting_open).performClick()
            assertTrue(panel.isHandwritingOpen && canvas.isShown)
        }
    }

    @Test fun rejectionPreservesTheCharacterAndUncertainDeliveryCannotBeResubmitted() = withCanvas { panel, canvas ->
        var selections = 0
        var edits = 0
        panel.onKeyboardAction = { edits++ }
        panel.onHandwritingCandidateSelected = {
            if (++selections == 1) CommitTextResult.REJECTED else CommitTextResult.UNKNOWN
        }
        drawStroke(canvas)
        panel.renderHandwritingCandidates(listOf("十"))
        val item = candidate(panel)
        control(panel, UiR.string.handwriting_enter).performClick()
        assertTrue(panel.containsHandwritingCandidate("十"))
        control(panel, UiR.string.handwriting_space).performClick()
        assertFalse(panel.containsHandwritingCandidate("十"))
        item.performClick()
        assertEquals(2, selections)
        assertEquals(0, edits)
    }

    private fun drawStroke(canvas: View) {
        canvas.layout(0, 0, 400, 200)
        touch(canvas, MotionEvent.ACTION_DOWN, 80f, 60f)
        touch(canvas, MotionEvent.ACTION_UP, 220f, 60f)
    }

    private fun control(panel: ZeroInputView, label: Int) =
        descendants(panel).first { it.contentDescription == panel.context.getString(label) }

    private fun candidate(panel: ZeroInputView) = descendants(panel).first {
        it.contentDescription == panel.context.getString(UiR.string.handwriting_candidate_value, "十")
    }

    private fun withCanvas(afterIdle: (() -> Unit)? = null, block: (ZeroInputView, View) -> Unit) {
        val mode = instrumentation.targetContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .putExtra("night", mode == Configuration.UI_MODE_NIGHT_YES)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        try {
            var result: Result<Unit>? = null
            instrumentation.runOnMainSync {
                result = runCatching {
                    val panel = activity.keyboard
                    assertEquals(mode, panel.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
                    control(panel, UiR.string.handwriting_open).performClick()
                    assertTrue(panel.isHandwritingOpen)
                    block(panel, control(panel, UiR.string.handwriting_canvas))
                }
            }
            checkNotNull(result).getOrThrow()
            if (afterIdle != null) {
                instrumentation.waitForIdleSync()
                afterIdle()
            }
        } finally { instrumentation.runOnMainSync { activity.keyboard.release(); activity.finish() } }
    }

    private fun pointerEvent(canvas: View, action: Int, vararg ids: Int, index: Int = 0, flags: Int = 0) {
        val time = SystemClock.uptimeMillis()
        val properties = Array(ids.size) { i -> MotionEvent.PointerProperties().apply { id = ids[i] } }
        val coordinates = Array(ids.size) { i -> MotionEvent.PointerCoords().apply {
            x = if (ids[i] == 0) 200f else 300f
            y = 100f
        } }
        val event = MotionEvent.obtain(time, time, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            ids.size, properties, coordinates, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, flags)
        try { canvas.dispatchTouchEvent(event) } finally { event.recycle() }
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
