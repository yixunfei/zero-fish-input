package dev.zeroinput.ime.ai

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class AiToolTaskActivityTest {
    @Before fun allowPrivateReceiverInTheApi28Sandbox() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
    }

    @Test fun clearingFilesBeforeMetadataDeliveryKeepsTheListEmptyAndDoesNotEraseANewDraft() {
        val page = Robolectric.buildActivity(AiToolTaskActivity::class.java).setup()
        val activity = page.get()
        val graph = (activity.application as ZeroInputApplication).graph
        fun button(label: Int) = activity.window.decorView.texts().single { it.text.toString() == activity.getString(label) }
        try {
            button(R.string.ai_tool_pick).performClick()
            val request = shadowOf(activity).nextStartedActivityForResult
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
            assertTrue(activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://fixture/public"))))
            // Wait for the metadata worker while the UI callback is still queued.
            graph.aiDocumentExecutor.submit {}.get(5, TimeUnit.SECONDS)
            assertFalse(button(R.string.ai_tool_pick).isEnabled)
            button(R.string.ai_tool_clear_files).performClick()
            val prompt = activity.findViewById<EditText>(R.id.ai_tool_prompt)
            prompt.setText("New public task")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31))
            assertTrue(button(R.string.ai_tool_pick).isEnabled)
            assertTrue(activity.window.decorView.texts().none { it.text.toString() == activity.getString(R.string.ai_tool_read) })
            assertEquals("New public task", prompt.text.toString())
        } finally { page.pause().stop().destroy() }
    }

    @Test fun recreationKeepsOnlyTheGenericWarningAndDoesNotRestartTheTask() {
        val state = Bundle().apply { putString("task_interruption", AiTaskInterruption.UNCERTAIN.name) }
        val page = Robolectric.buildActivity(AiToolTaskActivity::class.java).create(state).start().resume().visible()
        page.get().findViewById<EditText>(R.id.ai_tool_prompt).setText("Public draft")
        val saved = Bundle()
        page.pause().saveInstanceState(saved).stop().destroy()
        assertEquals(setOf("task_interruption"), saved.keySet())
        val restored = Robolectric.buildActivity(AiToolTaskActivity::class.java).create(saved).start().resume().visible()
        try {
            val activity = restored.get()
            assertTrue(activity.window.decorView.texts().any { it.text.toString() == activity.getString(R.string.ai_tool_uncertain) })
            assertTrue(activity.findViewById<EditText>(R.id.ai_tool_prompt).text.isEmpty())
            assertFalse((activity.application as ZeroInputApplication).graph.aiTaskRuntime.running)
        } finally { restored.pause().stop().destroy() }
    }

    private fun View.texts(): List<TextView> = when (this) {
        is TextView -> listOf(this)
        is ViewGroup -> (0 until childCount).flatMap { getChildAt(it).texts() }
        else -> emptyList()
    }
}
