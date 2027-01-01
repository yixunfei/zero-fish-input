package dev.zeroinput.ime

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.engine.api.GlideCandidate
import dev.zeroinput.engine.api.GlideLayout
import dev.zeroinput.engine.api.GlideRequest
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.core.EditorInputOptions
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.*
import dev.zeroinput.ime.ui.R as imeUiR
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Constructed public fixtures only; no editor text, personal catalog or screenshots of secrets. */
@RunWith(AndroidJUnit4::class)
class KeyboardPlacementAndGlideTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @androidx.annotation.RequiresApi(30)
    private fun alternative(keyboard: KeyboardPanel): View {
        val existing = WindowInspector.getGlobalWindowViews().toSet()
        val key = views(keyboard).filterIsInstance<TextView>().single { it.text.toString() == "q" }
        assertTrue(key.performLongClick())
        return WindowInspector.getGlobalWindowViews().filterNot { it in existing }.flatMap(::views)
            .single { it.contentDescription == "1" }
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledLiftCannotInsertALongPressAlternative() = withActivity { activity ->
        val actions = mutableListOf<KeyboardAction>()
        lateinit var option: View
        lateinit var row: ViewGroup
        instrumentation.waitForIdleSync()
        onMain {
            val keyboard = views(activity.keyboard).filterIsInstance<KeyboardPanel>().single()
            keyboard.onAction = { actions += it }
            option = alternative(keyboard)
            row = option.parent as ViewGroup
        }
        instrumentation.waitForIdleSync()
        for (root in listOf(row, option)) {
            onMain { root.dispatchTestTap(option, cancelled = true) }
            instrumentation.waitForIdleSync()
            onMain { assertTrue("Cancelled alternative typed a character", actions.isEmpty()) }
        }
        onMain { row.dispatchTestTap(option, cancelled = false) }
        instrumentation.waitForIdleSync()
        onMain { assertEquals(listOf(KeyboardAction.LiteralText("1")), actions) }
    }

    @SdkSuppress(minSdkVersion = 30)
    @Test fun dismissedAndReboundLongPressAlternativesCannotInsertText() = withActivity { activity ->
        instrumentation.waitForIdleSync()
        onMain {
            val keyboard = views(activity.keyboard).filterIsInstance<KeyboardPanel>().single()
            val actions = mutableListOf<KeyboardAction>()
            keyboard.onAction = { actions += it }
            val old = alternative(keyboard)
            keyboard.startEditor(EditorInputOptions())
            val current = alternative(keyboard)
            old.performClick()
            assertTrue(actions.isEmpty())
            keyboard.onUserInteraction = { keyboard.startEditor(EditorInputOptions()) }
            current.performClick()
            assertTrue(actions.isEmpty())
            keyboard.onUserInteraction = {}
            val fresh = alternative(keyboard)
            fresh.performClick()
            fresh.performClick()
            assertEquals(listOf(KeyboardAction.LiteralText("1")), actions)
        }
    }

    @Test fun allModesStayInsideViewportAndRestoreFromMinimizedState() = withActivity { activity ->
        lateinit var host: KeyboardLayoutHost
        onMain {
            (activity.keyboard.parent as ViewGroup).removeView(activity.keyboard)
            host = KeyboardLayoutHost(activity.keyboard.context, activity.keyboard)
            activity.setContentView(FrameLayout(activity).apply {
                addView(host, FrameLayout.LayoutParams(-1, -1))
            })
        }
        for (mode in KeyboardPlacementMode.entries) {
            onMain { host.selectMode(mode) }
            instrumentation.waitForIdleSync()
            onMain {
                val bounds = host.inputBounds()
                assertTrue(bounds.left >= 0 && bounds.top >= 0)
                assertTrue(bounds.right <= host.width && bounds.bottom <= host.height)
                assertTrue(bounds.width() > 0 && bounds.height() > 0)
                if (mode == KeyboardPlacementMode.FLOATING) host.setMinimized(true)
            }
            instrumentation.waitForIdleSync()
            if (mode == KeyboardPlacementMode.FLOATING) {
                onMain {
                    assertTrue(host.minimized)
                    assertEquals(View.GONE, activity.keyboard.visibility)
                    val restore = views(host).first { it.contentDescription?.toString() == activity.getString(imeUiR.string.keyboard_restore) }
                    restore.performClick()
                }
                instrumentation.waitForIdleSync()
                onMain { assertFalse(host.minimized); assertEquals(View.VISIBLE, activity.keyboard.visibility) }
            }
            capture("placement-${mode.name.lowercase()}.png")
        }
    }

    @Test fun resizingAndBothHandsPreserveAllTouchTargets() = withActivity { activity ->
        onMain {
            (activity.keyboard.parent as ViewGroup).removeView(activity.keyboard)
            val host = KeyboardLayoutHost(activity, activity.keyboard)
            for (width in listOf(320, 411, 800)) for (mode in KeyboardPlacementMode.entries) {
                host.applyPlacement(KeyboardPlacement(mode, oneHandWidth = 0.65f, floatingWidth = 0.5f,
                    horizontalPosition = 1f, verticalPosition = 1f, heightScale = 1.4f))
                host.measure(View.MeasureSpec.makeMeasureSpec(dp(activity, width), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dp(activity, 650), View.MeasureSpec.AT_MOST))
                host.layout(0, 0, host.measuredWidth, host.measuredHeight)
                assertTrue(host.inputBounds().right <= host.width)
                assertTrue(host.inputBounds().bottom <= host.height)
                assertTrue(activity.keyboard.measuredWidth > 0)
            }
            host.release()
        }
    }

    @Test fun glideOwnsItsStrokeWithoutSendingTapKeysAndCancelDropsIt() = withActivity { activity ->
        instrumentation.waitForIdleSync()
        onMain {
            val keyboard = views(activity.keyboard).filterIsInstance<KeyboardPanel>().single()
            keyboard.configureGlide(GlideLayout.ENGLISH_QWERTY)
            val taps = mutableListOf<KeyboardAction>()
            var request: GlideRequest? = null
            keyboard.onAction = { taps += it }
            keyboard.onGlideRequest = { value, _ -> request = value }
            keyboard.traceGlide("hello", interval = 35L)
            assertTrue(taps.isEmpty())
            assertEquals(GlideLayout.ENGLISH_QWERTY, request?.layout)
            assertTrue(requireNotNull(request).keys.size >= 26)
            request = null
            keyboard.traceGlide("world", interval = 35L, cancel = true)
            assertNull(request)
            assertTrue(taps.isEmpty())
        }
    }

    @Test fun longGlideKeepsTurnsAfterThePointLimitWithoutSendingTapKeys() = withActivity { activity ->
        instrumentation.waitForIdleSync()
        onMain {
            val keyboard = views(activity.keyboard).filterIsInstance<KeyboardPanel>().single()
            keyboard.configureGlide(GlideLayout.ENGLISH_QWERTY)
            val taps = mutableListOf<KeyboardAction>()
            val strokes = mutableListOf<GlideRequest>()
            keyboard.onAction = { taps += it }
            keyboard.onGlideRequest = { request, _ -> strokes += request }
            val steps = 160
            val interval = 4L
            val centers = keyboard.traceGlide("world", steps, interval)
            assertTrue(taps.isEmpty())
            val points = strokes.single().points
            assertTrue(points.size <= GlideRequest.MAX_POINTS)
            assertEquals(0L, points.first().elapsedMillis)
            assertEquals((centers.lastIndex * steps + 1) * interval, points.last().elapsedMillis)
            centers.forEachIndexed { index, (x, y) ->
                assertTrue(points.any { kotlin.math.abs(it.elapsedMillis - index * steps * interval) <= 3 * interval &&
                    kotlin.math.abs(it.x * keyboard.width - x) < 2 && kotlin.math.abs(it.y * keyboard.height - y) < 2 })
            }
        }
    }

    @Test fun batchedMoveOutsideTheKeyboardCancelsAnActiveGlide() = withActivity { activity ->
        instrumentation.waitForIdleSync()
        onMain {
            val keyboard = views(activity.keyboard).filterIsInstance<KeyboardPanel>().single()
            keyboard.configureGlide(GlideLayout.ENGLISH_QWERTY)
            keyboard.onAction = { fail("Cancelled glide sent a key") }
            keyboard.onGlideRequest = { _, _ -> fail("Cancelled glide reached recognition") }
            val start = SystemClock.uptimeMillis()
            val (x, y) = keyboard.glideKeyCenter('q')
            val (endX, endY) = keyboard.glideKeyCenter('p')
            send(keyboard, start, start, MotionEvent.ACTION_DOWN, x, y)
            send(keyboard, start, start + 20, MotionEvent.ACTION_MOVE, endX, endY)
            val move = MotionEvent.obtain(start, start + 30, MotionEvent.ACTION_MOVE, endX, -10f, 0)
            try {
                move.addBatch(start + 40, endX, endY, 1f, 1f, 0)
                assertEquals(1, move.historySize)
                keyboard.dispatchTouchEvent(move)
            } finally { move.recycle() }
            send(keyboard, start, start + 50, MotionEvent.ACTION_UP, endX, endY)
        }
    }

    @Test fun dragResizeAndAccessibilityMoveUpdateBoundedPersistentPlacement() = withActivity { activity ->
        lateinit var host: KeyboardLayoutHost
        val saved = mutableListOf<KeyboardPlacement>()
        onMain {
            (activity.keyboard.parent as ViewGroup).removeView(activity.keyboard)
            host = KeyboardLayoutHost(activity.keyboard.context, activity.keyboard)
            host.onPlacementChanged = { saved += it }
            host.applyPlacement(KeyboardPlacement(KeyboardPlacementMode.FLOATING,
                floatingWidth = 0.8f, horizontalPosition = 0.5f, verticalPosition = 0.5f))
            activity.setContentView(FrameLayout(activity).apply { addView(host, FrameLayout.LayoutParams(-1, -1)) })
        }
        instrumentation.waitForIdleSync()
        onMain {
            val move = views(host).first { it.contentDescription == activity.getString(imeUiR.string.keyboard_move) }
            drag(move, -10_000f, -10_000f)
            assertEquals(0f, host.placement.horizontalPosition)
            assertEquals(0f, host.placement.verticalPosition)
            assertEquals(host.placement, saved.last())
            assertTrue(move.performAccessibilityAction(AccessibilityActionCompat.ACTION_SCROLL_RIGHT.id, null))
            assertEquals(0.1f, host.placement.horizontalPosition, 0.001f)
            val resize = views(host).first { it.contentDescription == activity.getString(imeUiR.string.keyboard_resize) }
            drag(resize, -40f, 50f)
            assertTrue(host.placement.floatingWidth < 0.8f)
            assertTrue(host.placement.heightScale > 1f)
            assertEquals(host.placement, saved.last())
        }
        instrumentation.waitForIdleSync()
        onMain {
            val bounds = host.inputBounds()
            assertTrue(bounds.left >= 0 && bounds.top >= 0 && bounds.right <= host.width && bounds.bottom <= host.height)
            host.selectMode(KeyboardPlacementMode.RIGHT_HAND)
        }
        instrumentation.waitForIdleSync()
        onMain {
            val initialWidth = host.placement.oneHandWidth
            val resize = views(host).first { it.contentDescription == activity.getString(imeUiR.string.keyboard_resize) }
            drag(resize, 30f, 0f)
            assertTrue(host.placement.oneHandWidth < initialWidth)
        }
    }

    @Test fun resizeOnlyChangesTheVisibleLayoutsSizeForTouchAndAccessibility() = withPlacement { host, saved ->
        val initial = host.placement
        val resize = placementControl(host, imeUiR.string.keyboard_resize)
        fun enlarge() = assertTrue(resize.performAccessibilityAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD.id, null))
        drag(resize, 24f, 12f)
        assertEquals(initial.oneHandWidth, saved.last().oneHandWidth)
        val resized = host.placement
        enlarge()
        val floating = host.placement
        assertEquals(initial.oneHandWidth, floating.oneHandWidth)
        assertTrue(floating.floatingWidth > resized.floatingWidth && floating.heightScale > resized.heightScale)
        host.selectMode(KeyboardPlacementMode.LEFT_HAND)
        drag(resize, -30f, 20f)
        val left = host.placement
        assertTrue(left.oneHandWidth < initial.oneHandWidth)
        assertEquals(floating.copy(mode = left.mode, oneHandWidth = left.oneHandWidth), left)
        host.selectMode(KeyboardPlacementMode.RIGHT_HAND)
        assertEquals(left.oneHandWidth, host.placement.oneHandWidth)
        enlarge()
        val right = host.placement
        assertTrue(right.oneHandWidth > left.oneHandWidth)
        host.selectMode(KeyboardPlacementMode.FLOATING)
        assertEquals(floating.copy(oneHandWidth = right.oneHandWidth), saved.last())
    }

    @Test fun cancelledMoveRestoresExactPositionWithoutSavingOrAcceptingALateLift() = withPlacement { host, saved ->
        val initial = host.placement
        val move = placementControl(host, imeUiR.string.keyboard_move)
        val time = beginDrag(move)
        assertNotEquals(initial, host.placement)
        send(move, time + 60, time + 60, MotionEvent.ACTION_CANCEL, 42f, 34f)
        send(move, time, time + 70, MotionEvent.ACTION_UP, 42f, 34f)
        assertTrue("Cancelled movement must not save rounded coordinates", saved.isEmpty())
        assertEquals(initial, host.placement)
        drag(move, 24f, 12f)
        assertEquals(host.placement, saved.single())
        assertNotEquals(initial, host.placement)
    }

    @Test fun systemCancellationAndFocusLossRevokeResizePreviews() = withPlacement { host, saved ->
        val initial = host.placement
        val resize = placementControl(host, imeUiR.string.keyboard_resize)
        for (focusLoss in listOf(false, true)) {
            val time = beginDrag(resize)
            assertNotEquals(initial, host.placement)
            if (focusLoss) {
                host.dispatchWindowFocusChanged(false)
                host.dispatchWindowFocusChanged(true)
            } else host.cancelPendingInputEvents()
            assertEquals(initial, host.placement)
            send(resize, time, time + 70, MotionEvent.ACTION_UP, 42f, 34f)
            assertTrue(saved.isEmpty())
            assertEquals(initial, host.placement)
        }
        drag(resize, 24f, 12f)
        assertEquals(host.placement, saved.single())
    }

    @Test fun changingHandsDuringResizeCannotSaveAnOldModeOrItsPreview() = withPlacement { host, saved ->
        val initial = host.placement.copy(mode = KeyboardPlacementMode.LEFT_HAND)
        host.applyPlacement(initial)
        val resize = placementControl(host, imeUiR.string.keyboard_resize)
        val time = beginDrag(resize)
        host.selectMode(KeyboardPlacementMode.RIGHT_HAND)
        send(resize, time, time + 70, MotionEvent.ACTION_UP, 42f, 34f)
        val expected = initial.copy(mode = KeyboardPlacementMode.RIGHT_HAND)
        assertEquals(expected, host.placement)
        assertEquals(listOf(expected), saved)
    }

    @Test fun replacedFloatingGeometryWinsOverAnOlderDragAndRestoresTheKeyboard() = withPlacement { host, saved ->
        val replacement = host.placement.copy(horizontalPosition = .1f, verticalPosition = .2f)
        val move = placementControl(host, imeUiR.string.keyboard_move)
        val time = beginDrag(move)
        host.applyPlacement(replacement)
        send(move, time, time + 70, MotionEvent.ACTION_UP, 42f, 34f)
        assertEquals(replacement, host.placement)
        assertTrue(saved.isEmpty())
        host.setMinimized(true)
        host.applyPlacement(replacement.copy(mode = KeyboardPlacementMode.DOCKED))
        assertFalse(host.minimized)
        assertEquals(View.VISIBLE, host.keyboard.visibility)
    }

    @Test fun movingVerticallyAtFullWidthPreservesTheSavedHorizontalPosition() = withPlacement { host, saved ->
        val initial = host.placement.copy(floatingWidth = 1f)
        host.applyPlacement(initial)
        layoutHost(host)
        val move = placementControl(host, imeUiR.string.keyboard_move)
        drag(move, 0f, -36f)
        assertEquals(initial.horizontalPosition, saved.single().horizontalPosition)
        assertTrue(host.placement.verticalPosition < initial.verticalPosition)
    }

    @Test fun expandedPanelCannotResizeTheKeyboardThatWillReopenBelowIt() = withPlacement { host, saved ->
        val resize = placementControl(host, imeUiR.string.keyboard_resize)
        val enlarge = AccessibilityActionCompat.ACTION_SCROLL_FORWARD.id
        val shrink = AccessibilityActionCompat.ACTION_SCROLL_BACKWARD.id
        placementControl(host, imeUiR.string.handwriting_open).performClick()
        for (mode in listOf(KeyboardPlacementMode.LEFT_HAND, KeyboardPlacementMode.RIGHT_HAND,
            KeyboardPlacementMode.FLOATING)) {
            val initial = KeyboardPlacement(mode, oneHandWidth = .75f, floatingWidth = .75f)
            host.applyPlacement(initial)
            layoutHost(host)
            val compactWidth = host.inputBounds().width()
            val count = saved.size
            placementControl(host, imeUiR.string.panel_expand).performClick()
            layoutHost(host)
            assertTrue(host.keyboard.isPanelExpanded)
            assertEquals(host.width, host.inputBounds().width())
            assertFalse(resize.isEnabled)
            drag(resize, 36f, 0f)
            assertFalse(resize.performAccessibilityAction(enlarge, null))
            assertFalse(resize.performAccessibilityAction(shrink, null))
            assertEquals(initial, host.placement)
            assertEquals(count, saved.size)
            placementControl(host, imeUiR.string.panel_collapse).performClick()
            layoutHost(host)
            assertFalse(host.keyboard.isPanelExpanded)
            assertTrue(resize.isEnabled)
            assertEquals(compactWidth, host.inputBounds().width())
            assertTrue(resize.performAccessibilityAction(enlarge, null))
            assertEquals(count + 1, saved.size)
            host.applyPlacement(saved.last())
            layoutHost(host)
            assertTrue(host.inputBounds().width() > compactWidth)
        }
    }

    @Test fun cancelledLiftCannotCompleteANewDragOnTheSameHandle() = withPlacement { host, saved ->
        val initial = host.placement
        val move = placementControl(host, imeUiR.string.keyboard_move)
        val old = beginDrag(move)
        host.cancelPendingInputEvents()
        val next = old + 100
        send(move, next, next, MotionEvent.ACTION_DOWN, 10f, 10f)
        send(move, old, next + 5, MotionEvent.ACTION_UP, 42f, 34f)
        assertTrue(saved.isEmpty())
        send(move, next, next + 20, MotionEvent.ACTION_UP, 1f, 10f)
        assertTrue(saved.single().horizontalPosition < initial.horizontalPosition)
        assertEquals(initial.verticalPosition, saved.single().verticalPosition)
    }

    @Test fun changingPanelsRevokesAnUnfinishedPlacementWithoutKeepingItsPreview() = withPlacement { host, saved ->
        val initial = host.placement
        val resize = placementControl(host, imeUiR.string.keyboard_resize)
        val time = beginDrag(resize)
        placementControl(host, imeUiR.string.handwriting_open).performClick()
        assertTrue(host.keyboard.isHandwritingOpen)
        send(resize, time, time + 70, MotionEvent.ACTION_UP, 42f, 34f)
        assertEquals(initial, host.placement)
        assertTrue(saved.isEmpty())
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun systemRejectedPointerLiftDoesNotStoreTheResize() = withPlacement { host, saved ->
        val initial = host.placement
        val resize = placementControl(host, imeUiR.string.keyboard_resize)
        val time = beginDrag(resize)
        val up = MotionEvent.obtain(time, time + 70, MotionEvent.ACTION_UP, 1,
            arrayOf(MotionEvent.PointerProperties().apply { id = 0 }),
            arrayOf(MotionEvent.PointerCoords().apply { x = 42f; y = 34f }),
            0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.FLAG_CANCELED)
        try { resize.dispatchTouchEvent(up) } finally { up.recycle() }
        assertEquals(initial, host.placement)
        assertTrue(saved.isEmpty())
    }

    private fun withPlacement(check: (KeyboardLayoutHost, List<KeyboardPlacement>) -> Unit) = withActivity { activity ->
        onMain {
            (activity.keyboard.parent as ViewGroup).removeView(activity.keyboard)
            val host = KeyboardLayoutHost(activity, activity.keyboard)
            val saved = mutableListOf<KeyboardPlacement>()
            try {
                host.onPlacementChanged = { saved += it }
                host.applyPlacement(KeyboardPlacement(KeyboardPlacementMode.FLOATING,
                    floatingWidth = .72f, horizontalPosition = .537f, verticalPosition = .651f))
                layoutHost(host)
                check(host, saved)
            } finally { host.release() }
        }
    }

    private fun layoutHost(host: KeyboardLayoutHost) {
        host.measure(View.MeasureSpec.makeMeasureSpec(dp(host.context, 411), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(host.context, 720), View.MeasureSpec.AT_MOST))
        host.layout(0, 0, host.measuredWidth, host.measuredHeight)
    }

    private fun placementControl(host: KeyboardLayoutHost, label: Int) =
        views(host).first { it.contentDescription == host.context.getString(label) }

    private fun beginDrag(view: View): Long {
        val time = SystemClock.uptimeMillis()
        send(view, time, time, MotionEvent.ACTION_DOWN, 10f, 10f)
        send(view, time, time + 50, MotionEvent.ACTION_MOVE, 42f, 34f)
        return time
    }

    private fun drag(view: View, dx: Float, dy: Float) {
        val time = SystemClock.uptimeMillis()
        send(view, time, time, MotionEvent.ACTION_DOWN, 10f, 10f)
        send(view, time, time + 50, MotionEvent.ACTION_MOVE, 10f + dx, 10f + dy)
        send(view, time, time + 100, MotionEvent.ACTION_UP, 10f + dx, 10f + dy)
    }

    @Test fun ordinaryTapStillSendsExactlyOneKeyWithGlideEnabled() = withActivity { activity ->
        instrumentation.waitForIdleSync()
        onMain {
            val keyboard = views(activity.keyboard).filterIsInstance<KeyboardPanel>().single()
            keyboard.configureGlide(GlideLayout.ENGLISH_QWERTY)
            val taps = mutableListOf<KeyboardAction>()
            keyboard.onAction = { taps += it }
            keyboard.traceGlide("h", interval = 35L)
            assertEquals(listOf(KeyboardAction.Text("h")), taps)
        }
    }

    private val choice = GlideCandidate("ni", "ni", 0.9f)

    private fun ZeroInputView.showChoices(values: List<GlideCandidate> = listOf(choice)) {
        beginGlideRecognition()
        renderGlideCandidates(values)
    }

    private fun ZeroInputView.glideButton(cancel: Boolean = false): View {
        val description = if (cancel) context.getString(imeUiR.string.glide_cancel)
            else context.getString(imeUiR.string.glide_choose, choice.displayText)
        return views(this).single { it.isShown && it.contentDescription == description }
    }

    @Test fun glideFromMoreShowsProgressChoicesAndErrorsUntilCancelled() = withActivity { activity ->
        onMain {
            with(activity.keyboard) {
                val word = GlideCandidate("hello", "hello", 0.9f)
                renderSession(InputSessionState(language = InputLanguage.ENGLISH))
                configureGlide(true)
                fun hasText(text: String) = views(this).filterIsInstance<TextView>().any { it.isShown && it.text == text }
                fun openTools() {
                    views(this).first { it.isShown && it.contentDescription == context.getString(imeUiR.string.keyboard_tools) }
                        .performClick()
                    assertTrue(canNavigateBack)
                }
                for (failed in listOf(false, true)) {
                    openTools()
                    beginGlideRecognition()
                    assertFalse(canNavigateBack)
                    assertTrue(hasText(context.getString(imeUiR.string.glide_recognizing)))
                    val cancel = glideButton(cancel = true)
                    renderGlideCandidates(if (failed) emptyList() else listOf(word), failed)
                    val result = if (failed) context.getString(imeUiR.string.glide_unavailable) else word.displayText
                    assertTrue(hasText(result))
                    cancel.performClick()
                    assertFalse(cancel.isShown)
                    assertFalse(hasText(result))
                    openTools()
                    assertTrue(navigateBack())
                    assertFalse(hasText(result))
                }
            }
        }
    }

    @Test fun oldGlideButtonsCannotAffectReplacementResults() = withActivity { activity ->
        onMain {
            with(activity.keyboard) {
                var interactions = 0
                var selections = 0
                onUserInteraction = { interactions++ }
                onGlideCandidateSelected = { selections++ }
                beginGlideRecognition()
                val oldCancel = glideButton(cancel = true)
                renderGlideCandidates(listOf(choice))
                assertSame(oldCancel, glideButton(cancel = true))
                val oldChoice = glideButton()
                clearGlideCandidates()
                showChoices()
                oldChoice.performClick()
                oldCancel.performClick()
                assertEquals(0, selections)
                assertEquals(0, interactions)
                onUserInteraction = { interactions++; showChoices() }
                glideButton(cancel = true).performClick()
                assertEquals(1, interactions)
                glideButton().performClick()
                assertEquals(1, selections)
            }
        }
    }

    @Test fun glideChoicesRetireWithTheirInputContext() = withActivity { activity ->
        onMain {
            with(activity.keyboard) {
                val state = InputSessionState()
                onGlideCandidateSelected = { fail("Retired glide result was selected") }
                fun checkRetired(change: () -> Unit) {
                    configureGlide(true)
                    renderActiveDoublePinyin(DoublePinyinScheme.OFF)
                    renderSession(state)
                    showChoices()
                    val old = glideButton()
                    renderSession(state)
                    assertSame(old, glideButton())
                    change()
                    assertFalse(old.isShown)
                    old.performClick()
                }
                checkRetired { startEditor(EditorInputOptions(), restarting = true) }
                checkRetired { cancelPendingInputEvents() }
                checkRetired { dispatchWindowFocusChanged(false); dispatchWindowFocusChanged(true) }
                checkRetired { configureGlide(false) }
                checkRetired { renderSession(state.copy(language = InputLanguage.ENGLISH)) }
                checkRetired { renderActiveDoublePinyin(DoublePinyinScheme.MICROSOFT) }
                checkRetired { renderSession(state.copy(privacy = state.privacy.copy(suggestionsAllowed = false))) }
                checkRetired { renderSession(state.copy(snapshot = state.snapshot.copy(rawInput = "n"))) }
                beginGlideRecognition()
                configureGlide(false)
                configureGlide(true)
                renderGlideCandidates(listOf(choice))
                assertFalse(views(this).any { it.isShown && it.contentDescription == context.getString(imeUiR.string.glide_cancel) })
            }
        }
    }

    @Test fun newGlideResultsStartAtTheFirstChoice() = withActivity { activity ->
        val choices = listOf(choice) + List(15) { choice.copy(displayText = "nihao$it") }
        var selections = 0
        onMain {
            activity.keyboard.onGlideCandidateSelected = { selections++ }
            activity.keyboard.showChoices(choices)
        }
        instrumentation.waitForIdleSync()
        onMain {
            val scroll = activity.keyboard.glideButton().parent.parent as HorizontalScrollView
            val time = SystemClock.uptimeMillis()
            val y = scroll.height / 2f
            send(scroll, time, time, MotionEvent.ACTION_DOWN, scroll.width * 0.8f, y)
            send(scroll, time, time + 20, MotionEvent.ACTION_MOVE, scroll.width * 0.6f, y)
            send(scroll, time, time + 40, MotionEvent.ACTION_MOVE, scroll.width * 0.4f, y)
            send(scroll, time, time + 60, MotionEvent.ACTION_UP, scroll.width * 0.2f, y)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(0, selections)
            val scroll = activity.keyboard.glideButton().parent.parent as HorizontalScrollView
            assertTrue(scroll.scrollX > 0)
            scroll.fling(5000)
            activity.keyboard.showChoices(choices)
        }
        SystemClock.sleep(350)
        onMain {
            val scroll = activity.keyboard.glideButton().parent.parent as HorizontalScrollView
            assertEquals(0, scroll.scrollX)
        }
    }

    @Test fun passwordAndNumericEditorsDisableGlide() = withActivity { activity ->
        onMain {
            val password = android.view.inputmethod.EditorInfo().apply {
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            activity.keyboard.startEditor(dev.zeroinput.ime.core.EditorInputOptions.from(password))
            activity.keyboard.renderSession(InputSessionState(privacy = dev.zeroinput.ime.core.privacy.EditorPrivacyPolicy()
                .evaluate(password, dev.zeroinput.ime.core.privacy.PrivacyConfiguration())))
            assertNull(activity.keyboard.availableGlideLayout)
        }
    }

    private fun send(view: View, down: Long, time: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, time, action, x, y, 0)
        try { view.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    private fun withActivity(action: (KeyboardPreviewFixtureActivity) -> Unit) {
        val mode = instrumentation.targetContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .putExtra("night", mode == Configuration.UI_MODE_NIGHT_YES)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        try {
            assertEquals(mode, activity.keyboard.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
            action(activity)
        } finally { onMain { activity.finish() } }
    }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun dp(view: android.content.Context, value: Int) = (value * view.resources.displayMetrics.density).toInt()
    private fun capture(name: String) {
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            val folder = File(instrumentation.targetContext.getExternalFilesDir(null), "keyboard-fixtures").apply { mkdirs() }
            File(folder, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() }
    }
    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        requireNotNull(result).getOrThrow()
    }
}
