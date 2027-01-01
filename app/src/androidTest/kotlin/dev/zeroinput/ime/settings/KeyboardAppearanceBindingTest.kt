package dev.zeroinput.ime.settings

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.KeyboardBackground
import dev.zeroinput.ime.ui.KeyboardHeight
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.ime.ui.ToolbarLayout
import dev.zeroinput.ime.ui.ToolbarSpacing
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.ime.ui.R as UiR
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeyboardAppearanceBindingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun layoutAppliesBeforeImageAndStaysStableAcrossRebindingSuccessAndFailure() = onMain {
        val callbacks = mutableListOf<(Bitmap?) -> Unit>()
        val binding = KeyboardAppearanceBinding { _, callback -> callbacks += callback; AutoCloseable {} }
        val first = view()
        val second = view()
        val look = appearance("00000000-0000-0000-0000-000000000001").copy(
            height = KeyboardHeight.COMFORTABLE,
            toolbar = ToolbarLayout(spacing = ToolbarSpacing.RELAXED),
            backgroundColor = Color.RED,
            backgroundDim = 0,
        )
        val density = first.resources.displayMetrics.density
        fun layout(panel: ZeroInputView, rowDp: Int): KeyboardPanel {
            panel.measure(View.MeasureSpec.makeMeasureSpec((400 * density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec((800 * density).toInt(), View.MeasureSpec.AT_MOST))
            panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
            val views = descendants(panel)
            val keys = views.filterIsInstance<KeyboardPanel>().single()
            assertEquals((rowDp * density).toInt(), keys.getChildAt(0).height)
            val settings = views.first { it.contentDescription == panel.context.getString(UiR.string.keyboard_settings) }
            assertEquals((56 * density).toInt(), settings.layoutParams.width)
            return keys
        }
        val completions = mutableListOf<Boolean>()
        try {
            binding.apply(first, look) { fail("Replaced owner") }
            layout(first, 60)
            assertEquals(Color.RED, backgroundPixel(first))
            val compact = look.copy(height = KeyboardHeight.COMPACT)
            binding.apply(second, compact) { completions += it }
            val keys = layout(second, 48)
            assertEquals(Color.RED, backgroundPixel(second))
            assertTrue(completions.isEmpty())
            val key = descendants(keys).filterIsInstance<TextView>().first { it.text.toString() == "q" }
            var taps = 0
            second.onKeyboardAction = { taps++ }
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, key.width / 2f, key.height / 2f, 0)
                try { key.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN)
            callbacks.single()(bitmap(Color.BLUE))
            touch(MotionEvent.ACTION_UP)
            assertEquals(1, taps)
            layout(second, 48)
            assertEquals(Color.BLUE, backgroundPixel(second))
            assertEquals(listOf(true), completions)
            binding.apply(second, look.copy(imageRevision = "00000000-0000-0000-0000-000000000002")) { completions += it }
            layout(second, 60)
            assertEquals(Color.BLUE, backgroundPixel(second))
            callbacks[1](null)
            layout(second, 60)
            assertEquals(Color.RED, backgroundPixel(second))
            assertEquals(listOf(true, false), completions)
        } finally { binding.close(); first.release(); second.release() }
    }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    @Test fun sameImageTransfersToReplacementViewWithoutReloadOrSolidFrame() = onMain {
        val callbacks = mutableListOf<(Bitmap?) -> Unit>()
        val binding = KeyboardAppearanceBinding { _, callback -> callbacks += callback; AutoCloseable {} }
        val first = view()
        val second = view()
        val appearance = appearance("one")
        val pixels = bitmap(Color.BLUE)
        try {
            binding.apply(first, appearance)
            callbacks.single()(pixels)
            binding.apply(second, appearance)
            assertEquals(1, callbacks.size)
            assertFalse(pixels.isRecycled)
            assertNotNull(second.background)
            binding.close()
            assertTrue(pixels.isRecycled)
        } finally { binding.close(); first.release(); second.release() }
    }

    @Test fun changedImageKeepsOldPixelsUntilReplacementIsInstalledThenRecycles() = onMain {
        val callbacks = mutableListOf<(Bitmap?) -> Unit>()
        val binding = KeyboardAppearanceBinding { _, callback -> callbacks += callback; AutoCloseable {} }
        val view = view()
        val old = bitmap(Color.BLUE)
        val next = bitmap(Color.GREEN)
        try {
            binding.apply(view, appearance("one"))
            callbacks[0](old)
            binding.apply(view, appearance("two"))
            assertFalse(old.isRecycled)
            callbacks[1](next)
            assertNotNull(view.background)
            assertTrue(old.isRecycled)
            assertFalse(next.isRecycled)
        } finally { binding.close(); view.release() }
    }

    @Test fun cancelledPreviewCannotReportFailureOrReplaceTheNextImage() = onMain {
        val callbacks = mutableListOf<(Bitmap?) -> Unit>()
        val binding = KeyboardAppearanceBinding { _, callback -> callbacks += callback; AutoCloseable {} }
        val view = view()
        val outcomes = mutableListOf<Boolean>()
        try {
            binding.apply(view, appearance("00000000-0000-0000-0000-000000000001")) { outcomes += it }
            binding.close()
            binding.apply(view, appearance("00000000-0000-0000-0000-000000000002").copy(backgroundDim = 0)) {
                outcomes += it
            }
            callbacks[0](null)
            assertTrue(outcomes.isEmpty())
            callbacks[1](bitmap(Color.GREEN))
            assertEquals(listOf(true), outcomes)
            assertEquals(Color.GREEN, backgroundPixel(view))
        } finally { binding.close(); view.release() }
    }

    @Test fun pendingImageFollowsReplacementAndCloseRejectsLatePixels() = onMain {
        val callbacks = mutableListOf<(Bitmap?) -> Unit>()
        val binding = KeyboardAppearanceBinding { _, callback -> callbacks += callback; AutoCloseable {} }
        val first = view()
        val second = view()
        var completions = 0
        try {
            binding.apply(first, appearance("one")) { fail("Old owner must not receive completion") }
            binding.apply(second, appearance("one")) { completions++ }
            val pixels = bitmap(Color.BLUE)
            callbacks.single()(pixels)
            assertEquals(1, completions)
            assertNotNull(second.background)
            binding.apply(second, appearance("two")) { completions++ }
            binding.close()
            val late = bitmap(Color.GREEN)
            callbacks[1](late)
            assertTrue(late.isRecycled)
            assertTrue(pixels.isRecycled)
            assertEquals(1, completions)
        } finally { binding.close(); first.release(); second.release() }
    }

    private fun appearance(id: String) = KeyboardAppearance(background = KeyboardBackground.IMAGE, imageRevision = id)
    private fun view() = ZeroInputView(ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_ZeroInput_InputMethod))
    private fun bitmap(color: Int) = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
    private fun backgroundPixel(view: ZeroInputView): Int {
        val rendered = bitmap(Color.BLACK)
        return try {
            view.background.setBounds(0, 0, 8, 8)
            view.background.draw(Canvas(rendered))
            rendered.getPixel(4, 4)
        } finally { rendered.recycle() }
    }
    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
