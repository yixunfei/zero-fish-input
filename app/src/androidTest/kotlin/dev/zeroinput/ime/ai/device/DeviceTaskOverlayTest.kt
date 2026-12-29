package dev.zeroinput.ime.ai.device

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class DeviceTaskOverlayTest {
    @Test fun shortMultilineAndLongReviewsKeepBothDecisionsInReachAtLargeFontScales() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val base = instrumentation.targetContext
        instrumentation.runOnMainSync {
            for (scale in listOf(1f, 2f)) for (locale in listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE)) {
                val context = base.createConfigurationContext(Configuration(base.resources.configuration).apply {
                    setLocale(locale)
                    fontScale = scale
                })
                fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
                for (detail in listOf("line\n".repeat(30), "word ".repeat(800))) {
                    val view = DeviceTaskOverlay(context, context.getString(R.string.ai_device_agent_action_review),
                        detail, approvalRequired = true)
                    for ((width, height) in listOf(640 to 300, 640 to 230, 320 to 480)) {
                        view.measure(View.MeasureSpec.makeMeasureSpec(dp(width), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(dp(height), View.MeasureSpec.AT_MOST))
                        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                        val scroll = view.getChildAt(1) as ScrollView
                        val row = view.getChildAt(2) as ViewGroup
                        assertEquals(detail, (scroll.getChildAt(0) as TextView).text.toString())
                        assertTrue(scroll.height > 0 && scroll.canScrollVertically(1))
                        assertTrue(scroll.bottom <= row.top && row.bottom <= view.height && view.height <= dp(height))
                        assertEquals(2, row.childCount)
                        for (i in 0..1) {
                            val button = row.getChildAt(i) as Button
                            assertTrue(button.left >= 0 && button.right <= row.width)
                            assertTrue(button.top >= 0 && button.bottom <= row.height)
                            assertTrue(button.width >= dp(48) && button.height >= dp(48))
                            var result: Boolean? = null
                            view.onDecision = { result = it }
                            assertTrue(button.performClick())
                            assertEquals(i == 1, result)
                        }
                    }
                }
            }
        }
    }
}
