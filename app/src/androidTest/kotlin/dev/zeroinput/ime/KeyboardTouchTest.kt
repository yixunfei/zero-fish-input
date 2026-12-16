package dev.zeroinput.ime

import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.engine.api.GlideLayout
import dev.zeroinput.ime.core.EditorInputOptions
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.ime.ui.R as imeUiR
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeyboardTouchTest {
    @Test fun everyRowHasContinuousTouchTargetsAndDispatchesBeforeReleaseReturns() = onMain {
        for (layout in ChineseKeyboardLayout.entries) {
            val panel = panel(layout)
            val actions = mutableListOf<KeyboardAction>()
            panel.onAction = { actions += it }
            var bottom = 0
            for (rowIndex in 0 until panel.childCount) {
                val row = panel.getChildAt(rowIndex) as ViewGroup
                assertEquals(bottom, row.top)
                bottom = row.bottom
                var right = 0
                for (index in 0 until row.childCount) {
                    val key = row.getChildAt(index)
                    assertEquals("No unhandled horizontal gap", right, key.left)
                    right = key.right
                    assertEquals(0, key.top)
                    assertEquals(row.height, key.bottom)
                }
                assertEquals(panel.width, right)
            }
            assertEquals(panel.height, bottom)
            val row = panel.getChildAt(0) as ViewGroup
            val key = row.getChildAt(1)
            tap(panel, key.left.toFloat(), row.top + row.height / 2f)
            assertEquals("UP must deliver input without waiting for another message or frame", 1, actions.size)
        }
    }

    @Test fun overlappingPointersDeliverBothKeysAndCancellationDeliversNeither() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        val actions = mutableListOf<KeyboardAction>()
        panel.onAction = { actions += it }
        val row = panel.getChildAt(0) as ViewGroup
        val first = row.getChildAt(0)
        val second = row.getChildAt(1)
        val x0 = first.left + first.width / 2f
        val x1 = second.left + second.width / 2f
        val y = row.height / 2f
        pointers(panel, MotionEvent.ACTION_DOWN, listOf(0 to x0), y)
        pointers(panel, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), listOf(0 to x0, 1 to x1), y)
        pointers(panel, MotionEvent.ACTION_POINTER_UP, listOf(0 to x0, 1 to x1), y)
        pointers(panel, MotionEvent.ACTION_UP, listOf(1 to x1), y)
        assertEquals(listOf(KeyboardAction.Text("q"), KeyboardAction.Text("w")), actions)
        actions.clear()
        pointers(panel, MotionEvent.ACTION_DOWN, listOf(0 to x0), y)
        panel.cancelPendingGestures()
        pointers(panel, MotionEvent.ACTION_UP, listOf(0 to x0), y)
        assertTrue(actions.isEmpty())
        pointers(panel, MotionEvent.ACTION_DOWN, listOf(0 to x0), y)
        pointers(panel, MotionEvent.ACTION_CANCEL, listOf(0 to x0), y)
        pointers(panel, MotionEvent.ACTION_UP, listOf(0 to x0), y)
        assertTrue(actions.isEmpty())
    }

    @Test fun batchedExcursionsAndOversizedMovesCancelLettersAndBackspace() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        val actions = mutableListOf<KeyboardAction>()
        panel.onAction = { actions += it }
        val letter = (panel.getChildAt(0) as ViewGroup).getChildAt(0)
        for (key in listOf(letter, panel.key(imeUiR.string.key_backspace))) {
            for (samples in listOf(1, 33)) {
                val now = SystemClock.uptimeMillis()
                pointers(key, MotionEvent.ACTION_DOWN, listOf(0 to 5f), 5f)
                val firstX = if (samples == 1) -key.width.toFloat() else 5f
                val move = MotionEvent.obtain(now, now, MotionEvent.ACTION_MOVE, firstX, 5f, 0)
                try {
                    repeat(samples) { move.addBatch(now + it + 1, 5f, 5f, 1f, 1f, 0) }
                    key.dispatchTouchEvent(move)
                    assertFalse(key.isPressed)
                } finally { move.recycle() }
                pointers(key, MotionEvent.ACTION_UP, listOf(0 to 5f), 5f)
                assertTrue(actions.isEmpty())
            }
            tap(key, 5f, 5f)
            assertEquals(1, actions.size)
            actions.clear()
        }
    }

    @Test fun focusLossAndPlatformCancellationRetirePendingKeys() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        val actions = mutableListOf<KeyboardAction>()
        panel.onAction = { actions += it }
        val letter = (panel.getChildAt(0) as ViewGroup).getChildAt(0)
        for (key in listOf(letter, panel.key(imeUiR.string.key_backspace))) {
            for (loseFocus in listOf(false, true)) {
                pointers(key, MotionEvent.ACTION_DOWN, listOf(0 to 5f), 5f)
                assertTrue(key.isPressed)
                if (loseFocus) {
                    panel.onWindowFocusChanged(false)
                    panel.onWindowFocusChanged(true)
                } else panel.cancelPendingInputEvents()
                assertFalse(key.isPressed)
                pointers(key, MotionEvent.ACTION_UP, listOf(0 to 5f), 5f)
                assertTrue(actions.isEmpty())
            }
        }
        tap(letter, 5f, 5f)
        assertEquals(listOf(KeyboardAction.Text("q")), actions)
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledPointerCannotTypeAndDoesNotCancelAnotherFinger() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        val actions = mutableListOf<KeyboardAction>()
        panel.onAction = { actions += it }
        val y = panel.getChildAt(0).height / 2f
        val first = 0 to panel.width * 0.05f
        val second = 1 to panel.width * 0.15f
        pointers(panel, MotionEvent.ACTION_DOWN, listOf(first), y)
        pointers(panel, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            listOf(first, second), y)
        pointers(panel, MotionEvent.ACTION_POINTER_UP, listOf(first, second), y, MotionEvent.FLAG_CANCELED)
        pointers(panel, MotionEvent.ACTION_UP, listOf(second), y)
        assertEquals(listOf(KeyboardAction.Text("w")), actions)
        val backspace = panel.key(imeUiR.string.key_backspace)
        for (key in listOf(panel, backspace)) {
            pointers(key, MotionEvent.ACTION_DOWN, listOf(first), y)
            pointers(key, MotionEvent.ACTION_UP, listOf(first), y, MotionEvent.FLAG_CANCELED)
        }
        assertEquals(listOf(KeyboardAction.Text("w")), actions)
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledReleaseCannotRecognizeGlideOrTurnSymbolPage() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        panel.configureGlide(GlideLayout.PINYIN_QWERTY)
        var requests = 0
        panel.onGlideRequest = { _, _ -> requests++ }
        fun swipe(flags: Int) {
            val y = panel.getChildAt(0).height / 2f
            pointers(panel, MotionEvent.ACTION_DOWN, listOf(0 to panel.width * 0.85f), y)
            pointers(panel, MotionEvent.ACTION_MOVE, listOf(0 to panel.width * 0.35f), y)
            pointers(panel, MotionEvent.ACTION_UP, listOf(0 to panel.width * 0.15f), y, flags)
        }
        swipe(MotionEvent.FLAG_CANCELED)
        assertEquals(0, requests)
        swipe(0)
        assertEquals(1, requests)
        panel.key(imeUiR.string.key_symbols).performClick()
        measure(panel)
        var changes = 0
        panel.onPageChanged = { changes++ }
        swipe(MotionEvent.FLAG_CANCELED)
        assertEquals(0, changes)
        swipe(0)
        assertEquals(1, changes)
    }

    @Test fun numericPressSurvivesLetterLayoutRefreshButNotEditorRestart() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        val actions = mutableListOf<KeyboardAction>()
        panel.onAction = { actions += it }
        panel.showNumbers()
        measure(panel)
        val point = listOf(0 to panel.width / 8f)
        val y = panel.getChildAt(0).height / 2f
        pointers(panel, MotionEvent.ACTION_DOWN, point, y)
        panel.setKeyboardLayout(ChineseKeyboardLayout.NINE_KEY)
        pointers(panel, MotionEvent.ACTION_UP, point, y)
        assertEquals(listOf(KeyboardAction.LiteralText("1")), actions)

        pointers(panel, MotionEvent.ACTION_DOWN, point, y)
        panel.startEditor(EditorInputOptions(), restarting = true)
        pointers(panel, MotionEvent.ACTION_UP, point, y)
        assertEquals(1, actions.size)
        panel.showLetters()
        assertEquals("2 ABC", (panel.getChildAt(0) as ViewGroup).getChildAt(1).contentDescription)
    }

    @Test fun symbolSwipeSurvivesDoublePinyinRefreshWithoutTyping() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        panel.key(imeUiR.string.key_symbols).performClick()
        measure(panel)
        var changes = 0
        var actions = 0
        panel.onPageChanged = { changes++ }
        panel.onAction = { actions++ }
        val y = panel.getChildAt(0).height / 2f
        pointers(panel, MotionEvent.ACTION_DOWN, listOf(0 to panel.width * 0.8f), y)
        pointers(panel, MotionEvent.ACTION_MOVE, listOf(0 to panel.width * 0.5f), y)
        panel.setDoublePinyinScheme(DoublePinyinScheme.MICROSOFT)
        pointers(panel, MotionEvent.ACTION_UP, listOf(0 to panel.width * 0.2f), y)
        assertEquals(1, changes)
        assertEquals(0, actions)
        panel.showLetters()
        assertNotNull(panel.key(imeUiR.string.key_semicolon))
    }

    @Test fun editorRestartDropsBothPendingAndActiveSymbolSwipes() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        assertTrue(panel.key(imeUiR.string.key_symbols).performClick())
        measure(panel)
        var changes = 0
        var actions = 0
        panel.onPageChanged = { changes++ }
        panel.onAction = { actions++ }
        fun send(action: Int, x: Float) = pointers(panel, action, listOf(0 to panel.width * x),
            panel.getChildAt(0).height / 2f)
        for (active in listOf(false, true)) {
            send(MotionEvent.ACTION_DOWN, 0.8f)
            if (active) send(MotionEvent.ACTION_MOVE, 0.5f)
            panel.startEditor(EditorInputOptions(), restarting = true)
            send(MotionEvent.ACTION_MOVE, 0.3f)
            send(MotionEvent.ACTION_UP, 0.2f)
            assertEquals(0, changes)
        }
        send(MotionEvent.ACTION_DOWN, 0.8f)
        send(MotionEvent.ACTION_MOVE, 0.3f)
        send(MotionEvent.ACTION_UP, 0.2f)
        assertEquals(1, changes)
        assertEquals(0, actions)
    }

    @Test fun restartingDuringGlideStartDoesNotTurnTheOldDownIntoANewTap() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        panel.configureGlide(GlideLayout.PINYIN_QWERTY)
        var taps = 0
        panel.onAction = { taps++ }
        var starts = 0
        panel.onGlideStarted = {
            if (++starts == 1) panel.startEditor(EditorInputOptions())
        }
        val y = panel.getChildAt(0).height / 2f
        tap(panel, panel.width * 0.05f, y)
        assertEquals(1, starts)
        assertEquals(0, taps)
        tap(panel, panel.width * 0.05f, y)
        assertEquals(1, taps)
    }

    @Test fun pageChangeCannotResumeAfterInteractionRestartsEditor() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        var changes = 0
        panel.onPageChanged = { changes++ }
        panel.onUserInteraction = { panel.startEditor(EditorInputOptions()) }
        assertTrue(panel.key(imeUiR.string.key_symbols).performClick())
        assertEquals(0, changes)
        assertFalse(panel.canNavigateBack)
    }

    @Test fun backspaceChecksReleasePositionEvenWithoutAMove() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        val key = panel.key(imeUiR.string.key_backspace)
        val actions = mutableListOf<KeyboardAction>()
        panel.onAction = { actions += it }
        pointers(key, MotionEvent.ACTION_DOWN, listOf(0 to 5f), 5f)
        pointers(key, MotionEvent.ACTION_UP, listOf(0 to key.width.toFloat()), 5f)
        assertTrue(actions.isEmpty())
        tap(key, 5f, 5f)
        assertEquals(listOf(KeyboardAction.Backspace), actions)
    }

    @Test fun accessibleLongDeleteCannotFallThroughAfterEditorRestart() = onMain {
        val panel = panel(ChineseKeyboardLayout.FULL)
        var actions = 0
        panel.onAction = { actions++ }
        panel.onClearComposition = { panel.startEditor(EditorInputOptions()); false }
        assertTrue(panel.key(imeUiR.string.key_backspace).performLongClick())
        assertEquals(0, actions)
        panel.onClearComposition = { false }
        assertTrue(panel.key(imeUiR.string.key_backspace).performLongClick())
        assertEquals(1, actions)
    }

    private fun KeyboardPanel.key(description: Int) = children.filterIsInstance<ViewGroup>()
        .flatMap { it.children }.single { it.contentDescription == context.getString(description) }

    @Test fun symbolDigitsRemainLiteralInNineKeyMode() = onMain {
        val panel = panel(ChineseKeyboardLayout.NINE_KEY)
        val actions = mutableListOf<KeyboardAction>()
        panel.onAction = { actions += it }
        fun press(description: CharSequence) {
            val key = panel.children.filterIsInstance<ViewGroup>().flatMap { it.children }
                .single { it.contentDescription == description }
            assertTrue(key.performClick())
        }
        press(panel.context.getString(dev.zeroinput.ime.ui.R.string.key_symbols))
        press(panel.context.getString(dev.zeroinput.ime.ui.R.string.key_more_symbols))
        measure(panel)
        press("4")
        assertEquals(listOf(KeyboardAction.LiteralText("4")), actions)
    }

    private fun tap(panel: View, x: Float, y: Float) {
        pointers(panel, MotionEvent.ACTION_DOWN, listOf(0 to x), y)
        pointers(panel, MotionEvent.ACTION_UP, listOf(0 to x), y)
    }

    private fun pointers(panel: View, action: Int, points: List<Pair<Int, Float>>, y: Float, flags: Int = 0) {
        val properties = points.map { (id, _) -> MotionEvent.PointerProperties().apply { this.id = id; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coordinates = points.map { (_, x) -> MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f } }
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, points.size, properties.toTypedArray(), coordinates.toTypedArray(),
            0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, flags).also {
            panel.dispatchTouchEvent(it)
            it.recycle()
        }
    }

    private fun panel(layout: ChineseKeyboardLayout): KeyboardPanel {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_ZeroInput_InputMethod)
        return KeyboardPanel(context).apply { setKeyboardLayout(layout); measure(this) }
    }

    private fun measure(view: View) {
        val width = (320 * view.resources.displayMetrics.density).toInt()
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
