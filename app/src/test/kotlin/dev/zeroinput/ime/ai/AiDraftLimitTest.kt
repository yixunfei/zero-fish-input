package dev.zeroinput.ime.ai

import android.widget.EditText
import androidx.appcompat.view.ContextThemeWrapper
import dev.zeroinput.ai.api.AiLimits
import dev.zeroinput.ai.api.DeviceAgentLimits
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.device.AiDeviceAgentActivity
import dev.zeroinput.ime.ui.AiAssistantPanelView
import dev.zeroinput.ime.ui.R as UiR
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class AiDraftLimitTest {
    @Test fun instructionsAreNeverShortenedAtTheExpenseOfTheFinalCondition() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput)
        checkDraft(AiAssistantPanelView(context).findViewById(UiR.id.ai_assistant_prompt), AiLimits.MAX_INPUT_CHARS)
        checkDraft(AiNativePromptView(context).findViewById(R.id.ai_native_prompt), 8_192)
        checkDraft(AiToolTaskView(context).findViewById(R.id.ai_tool_prompt), 8_192)
        val activity = Robolectric.buildActivity(AiDeviceAgentActivity::class.java).setup()
        try {
            checkDraft(activity.get().findViewById(R.id.ai_device_task), DeviceAgentLimits.MAX_TASK_CHARS)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    private fun checkDraft(field: EditText, limit: Int) {
        val tooLong = "x".repeat(limit) + " only preview"
        val warning = field.context.getString(UiR.string.ai_draft_too_long, limit)
        field.setText(tooLong)
        assertTrue(field.text.isEmpty())
        assertEquals(warning, field.error.toString())
        field.setText("review only")
        assertNull(field.error)
        field.setText(tooLong)
        assertTrue(field.text.contentEquals("review only"))
        assertEquals(warning, field.error.toString())
        field.text.replace(0, field.length(), tooLong)
        assertTrue(field.text.contentEquals("review only"))
        assertEquals(warning, field.error.toString())
        field.text.replace(0, 6, "x".repeat(limit - 5) + "!")
        assertTrue(field.text.contentEquals("review only"))
        assertEquals(warning, field.error.toString())
        field.text.replace(0, 6, "x".repeat(limit - 5))
        assertNull(field.error)
        assertEquals(limit, field.length())
        field.text.insert(1, "!")
        assertEquals(warning, field.error.toString())
        assertTrue(field.text.endsWith(" only"))
        field.text.delete(0, 1)
        assertNull(field.error)
        field.text.replace(0, 1, "tail")
        assertEquals(warning, field.error?.toString())
        field.text.clear()
        assertTrue(field.text.isEmpty())
        assertNull(field.error)
        field.text.append(tooLong)
        assertTrue(field.text.isEmpty())
        assertEquals(warning, field.error?.toString())
    }
}
