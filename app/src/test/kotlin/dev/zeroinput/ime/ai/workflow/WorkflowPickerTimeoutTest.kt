package dev.zeroinput.ime.ai.workflow

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.TextView
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.AiConfigurationState
import dev.zeroinput.userdata.AiConfiguration
import java.time.Duration
import java.util.concurrent.locks.LockSupport
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class WorkflowPickerTimeoutTest {
    @Test fun expiredPickerDoesNotBlockReviewOrDeliverIntoAnotherPicker() {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val graph = app.graph
        val configuration = graph.javaClass.getDeclaredField("aiConfigurationState")
            .apply { isAccessible = true }.get(graph) as AiConfigurationState
        assertTrue(configuration.publish(configuration.revoke(), AiConfiguration(enabled = true), explicitControl = true))
        val controller = Robolectric.buildActivity(AiLocalWorkflowActivity::class.java).setup().windowFocusChanged(true)
        val page = controller.get()
        val main = shadowOf(Looper.getMainLooper())
        fun view(id: Int) = page.findViewById<View>(id)
        fun pick(): Int {
            assertEquals(View.VISIBLE, view(R.id.ai_workflow_review).visibility)
            view(R.id.ai_workflow_template).performClick()
            view(R.id.ai_workflow_review).performClick()
            // Wait for the actual validation result without adding work to the single-slot queue.
            val select = view(R.id.ai_workflow_pick_read)
            var attempts = 0
            while (select.visibility != View.VISIBLE && attempts++ < 500) {
                main.idle()
                if (select.visibility != View.VISIBLE) LockSupport.parkNanos(10_000_000L)
            }
            assertEquals(View.VISIBLE, select.visibility)
            select.performClick()
            val request = shadowOf(page).nextStartedActivityForResult
            assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
            return request.requestCode
        }
        try {
            val old = pick()
            main.idleFor(Duration.ofSeconds(121))
            assertEquals(page.getText(R.string.ai_workflow_expired), (view(R.id.ai_workflow_status) as TextView).text)
            val current = pick()
            assertNotEquals(old, current)
            shadowOf(page).callOnActivityResult(old, Activity.RESULT_OK, Intent().setData(Uri.parse("content://fixture/old")))
            main.idle()
            assertEquals(View.GONE, view(R.id.ai_workflow_read).visibility)
            assertEquals(View.GONE, view(R.id.ai_workflow_pick_read).visibility)
            assertEquals(View.GONE, view(R.id.ai_workflow_review).visibility)
            shadowOf(page).callOnActivityResult(current, Activity.RESULT_CANCELED, null)
            assertEquals(View.VISIBLE, view(R.id.ai_workflow_pick_read).visibility)
        } finally { controller.pause().stop().destroy() }
    }
}
