package dev.zeroinput.ime.ai.device
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ai.page.*
import dev.zeroinput.ime.ui.AiAssistantPanelView
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.RuntimeEnvironment

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [28], manifest = org.robolectric.annotation.Config.NONE, application = Application::class)
class BoundedTaskDisplayTest {
    private val context get() = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput)
    private fun all(v: View): List<String> = when(v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { all(v.getChildAt(it)) }
        else -> emptyList()
    }
    @Test fun completedMessageIncludesTheWholeTail() {
        for (length in listOf(2047, 2048, 2049, DeviceAgentLimits.MAX_MESSAGE_CHARS)) {
            val message = "a".repeat(length - 5) + "😀end"
            val view = DeviceTaskTimelineView(context)
            view.append(DeviceAgentEvent.Completed(message))
            val row = view.getChildAt(0) as ViewGroup
            assertEquals(View.GONE, row.getChildAt(1).visibility)
            row.getChildAt(0).performClick()
            assertEquals(View.VISIBLE, row.getChildAt(1).visibility)
            assertTrue(message in all(view))
        }
    }

    @Test fun queuePreviewEndsAtCodePointBoundary() {
        val view = AiAssistantPanelView(context)
        for (tail in listOf("😀", "𠀀")) {
            view.renderQueue(listOf("a".repeat(159) + tail), true)
            assertFalse(all(view).any { it.codePoints().anyMatch { cp -> cp in 0xD800..0xDFFF } })
            assertTrue(all(view).any { it.endsWith("…") })
            view.renderQueue(listOf("a".repeat(158) + tail), true)
            assertTrue(all(view).any { it.endsWith(tail) })
        }
    }
    @Test fun missingChildMarksPartialResult() {
        val root = object : PageTextNode {
            override val fullyVisible get() = true
            override val excluded get() = false
            override val text = "part"
            override val childCount get() = 1
            override fun child(index: Int): PageTextNode? = null
            override fun close() = Unit
        }
        val snapshot = PageTextCollector.collect(root) { true }
        assertTrue(snapshot.texts.size == 1 && snapshot.incomplete)
    }
    @Test fun emptyPartialPageShowsItsOwnHint() {
        val ctx = context
        val panel = dev.zeroinput.ime.ui.AiWorkbenchPanelView(ctx)
        fun checkPage(texts: List<String>?, partial: Boolean, label: Int) {
            panel.renderPage(texts, partial, false)
            assertTrue(ctx.getString(label) in all(panel))
        }
        checkPage(emptyList(), true, dev.zeroinput.ime.ui.R.string.ai_page_incomplete_empty)
        checkPage(emptyList(), false, dev.zeroinput.ime.ui.R.string.ai_page_empty)
        checkPage(listOf("part"), true, dev.zeroinput.ime.ui.R.string.ai_page_partial)
        checkPage(null, false, dev.zeroinput.ime.ui.R.string.ai_page_failed)
    }
}
