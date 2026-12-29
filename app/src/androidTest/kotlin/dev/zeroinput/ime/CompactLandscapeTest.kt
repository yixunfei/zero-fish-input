package dev.zeroinput.ime

import android.content.res.Configuration
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.settings.KeyboardThemeContext
import dev.zeroinput.ime.ui.KeyboardHeight
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.ime.ui.KeyboardTheme
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class CompactLandscapeTest {
    @Test fun dictationPreparationAndTimerKeepTheSameTouchTarget() = onMain {
        val source = InstrumentationRegistry.getInstrumentation().targetContext
        for ((width, height) in listOf(320 to 540, 540 to 320)) {
            for (language in listOf(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH)) {
                for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                    val config = Configuration(source.resources.configuration).apply {
                        setLocale(language)
                        uiMode = Configuration.UI_MODE_TYPE_NORMAL or night
                        orientation = if (width > height) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                        screenWidthDp = width
                        screenHeightDp = height
                    }
                    val context = KeyboardThemeContext.create(source.createConfigurationContext(config), KeyboardTheme.CLASSIC)
                    val panel = ZeroInputView(context)
                    try {
                        panel.renderDictationAvailability(true)
                        fun spaceKey() = descendants(panel).filterIsInstance<TextView>().single {
                            it.contentDescription == context.getString(UiR.string.dictation_hold)
                        }
                        fun bounds(): Rect {
                            panel.measure(View.MeasureSpec.makeMeasureSpec(dp(panel, width), View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(dp(panel, height), View.MeasureSpec.AT_MOST))
                            panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                            // The initial layout can replace four rows with the compact three-row keyboard.
                            val key = spaceKey()
                            assertEquals(View.VISIBLE, key.visibility)
                            assertTrue("Space at $width x $height measured ${key.width} x ${key.height}",
                                key.width >= dp(panel, 48) && key.height >= dp(panel, 48))
                            assertTrue(key.paint.measureText(key.text.toString()) <= key.width - key.totalPaddingLeft - key.totalPaddingRight)
                            return Rect(0, 0, key.width, key.height).also { panel.offsetDescendantRectToMyCoords(key, it) }
                        }
                        val expected = bounds()
                        val key = spaceKey()
                        assertNotNull(key.compoundDrawables[3])
                        fun status(text: String) {
                            assertEquals(expected, bounds())
                            val label = descendants(panel).filterIsInstance<TextView>().single { it.text == text }
                            assertTrue(label.height > 0 && label.layout.getLineEnd(label.lineCount - 1) == text.length)
                            assertTrue(label.layout.height <= label.height)
                        }
                        assertTrue(Rect(0, 0, panel.width, panel.height).contains(expected))
                        panel.renderDictationProgress(null, preparing = true)
                        status(context.getString(UiR.string.dictation_preparing))
                        assertEquals(expected, bounds())
                        panel.renderDictationProgress(24)
                        status(context.getString(UiR.string.dictation_elapsed_description, 24))
                        for (second in listOf(25, 29)) {
                            panel.renderDictationProgress(second)
                            status(context.getString(UiR.string.dictation_release_now))
                        }
                        panel.renderDictationProgress(null, loading = true)
                        status(context.getString(UiR.string.dictation_loading))
                        assertEquals(expected, bounds())
                        panel.renderDictationProgress(null, transcribing = true)
                        var cancelled = false
                        panel.onDictationRelease = { cancelled = !it }
                        status(context.getString(UiR.string.dictation_processing))
                        val message = descendants(panel).filterIsInstance<TextView>().single {
                            it.text == context.getString(UiR.string.dictation_processing)
                        }
                        descendants(message.parent as ViewGroup).filterIsInstance<TextView>().single {
                            it.text == context.getString(android.R.string.cancel) && it.visibility == View.VISIBLE
                        }.performClick()
                        assertTrue(cancelled)
                        panel.renderDictationProgress(null)
                        assertEquals(context.getString(UiR.string.dictation_hold), key.contentDescription)
                        assertEquals(expected, bounds())
                        panel.renderDictationAvailability(false)
                        assertNull(key.compoundDrawables[3])
                        assertEquals(context.getString(UiR.string.key_space), key.contentDescription)
                    } finally { panel.release() }
                }
            }
        }
    }

    @Test fun narrowLandscapeSearchLeavesEditorSpaceAndEveryKeyInsideTheWindow() = onMain {
        for (width in listOf(540, 592, 800)) for (height in listOf(280, 320, 360)) {
            val source = InstrumentationRegistry.getInstrumentation().targetContext
            val config = Configuration(source.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_LANDSCAPE
                screenWidthDp = width
                screenHeightDp = height
            }
            val context = KeyboardThemeContext.create(source.createConfigurationContext(config), KeyboardTheme.CLASSIC)
            val panel = ZeroInputView(context).apply { setKeyboardHeight(KeyboardHeight.COMFORTABLE) }
            descendants(panel).first { it.contentDescription == context.getString(UiR.string.expression_smileys) }.performClick()
            descendants(panel).first { it.contentDescription == context.getString(UiR.string.expression_search) }.performClick()
            panel.measure(View.MeasureSpec.makeMeasureSpec(dp(panel, width), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(dp(panel, height), View.MeasureSpec.AT_MOST))
            panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
            assertTrue("Landscape $width x $height must reserve editor space: ${panel.height}/${dp(panel, height - 48)}", panel.height <= dp(panel, height - 48))
            val keyboard = descendants(panel).filterIsInstance<KeyboardPanel>().single()
            for (key in descendants(keyboard).filter { it.isShown }) {
                val bounds = Rect(0, 0, key.width, key.height)
                panel.offsetDescendantRectToMyCoords(key, bounds)
                assertTrue("Every key must remain inside the panel", bounds.bottom <= panel.height && bounds.top >= 0)
                assertTrue(key.width > 0 && key.height > 0)
            }
            panel.release()
        }
    }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun dp(view: View, value: Int) = (value * view.resources.displayMetrics.density).toInt()
    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
