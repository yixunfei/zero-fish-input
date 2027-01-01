package dev.zeroinput.ime.ai.workflow

import android.app.Activity
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.AiConfigurationState
import dev.zeroinput.ime.ai.program.AiLocalProgramActivity
import dev.zeroinput.userdata.AiConfiguration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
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
class LocalToolsLifecycleTest {
    private val app get() = RuntimeEnvironment.getApplication() as ZeroInputApplication
    private val graph get() = app.graph
    private val main get() = shadowOf(Looper.getMainLooper())
    private val state get() = graph.javaClass.getDeclaredField("aiConfigurationState")
        .apply { isAccessible = true }.get(graph) as AiConfigurationState
    @Suppress("UNCHECKED_CAST")
    private val listeners get() = graph.javaClass.getDeclaredField("aiAvailabilityListeners")
        .apply { isAccessible = true }.get(graph) as List<() -> Unit>

    @Before fun settleInitialRead() {
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        graph.aiPersistenceExecutor.submit {}.get(5, TimeUnit.SECONDS)
        main.idle()
    }

    private fun publish(token: Long, enabled: Boolean) {
        graph.aiPersistenceExecutor.submit {
            check(state.publish(token, AiConfiguration(enabled = enabled), explicitControl = true))
            listeners.forEach { it() }
        }.get(5, TimeUnit.SECONDS)
        main.idle()
    }

    @Test fun bothPagesRecoverAfterFirstPublicationWithoutRestoringRevokedInputs() {
        fun <T : Activity> verify(type: Class<T>, fieldId: Int, example: Int) {
            val initial = listeners.size
            val token = state.revoke()
            val controller = Robolectric.buildActivity(type).setup().windowFocusChanged(true)
            val page = controller.get()
            try {
                val field = page.findViewById<EditText>(fieldId)
                assertFalse(field.isEnabled)
                publish(token, true)
                assertTrue(field.isEnabled)
                assertTrue(field.text.isEmpty())
                page.findViewById<View>(example).performClick()
                assertTrue(field.text.isNotEmpty())
                publish(state.revoke(), false)
                assertFalse(field.isEnabled)
                assertTrue(field.text.isEmpty())
                publish(state.revoke(), true)
                assertTrue(field.isEnabled)
                assertTrue(field.text.isEmpty())
                controller.pause()
                publish(state.revoke(), true)
                assertFalse(field.isEnabled)
            } finally {
                if (page.hasWindowFocus()) controller.windowFocusChanged(false)
                controller.stop().destroy()
            }
            assertEquals(initial, listeners.size)
        }
        verify(AiLocalProgramActivity::class.java, R.id.ai_local_source, R.id.ai_local_example)
        verify(AiLocalWorkflowActivity::class.java, R.id.ai_workflow_columns, R.id.ai_workflow_template)
    }

    @Test fun editingOnlyRemovesTheRevokedValidationAndReportsActualSaturationAsBusy() {
        publish(state.revoke(), true)
        val controller = Robolectric.buildActivity(AiLocalWorkflowActivity::class.java).setup().windowFocusChanged(true)
        val page = controller.get()
        val worker = graph.aiDocumentExecutor as ThreadPoolExecutor
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            worker.execute { entered.countDown(); release.await(10, TimeUnit.SECONDS) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val other = Runnable { error("Foreign request should still be queued") }
            worker.execute(other)
            val stage = page.findViewById<TextView>(R.id.ai_workflow_status)
            val review = page.findViewById<View>(R.id.ai_workflow_review)
            val steps = page.findViewById<EditText>(R.id.ai_workflow_steps)
            page.findViewById<View>(R.id.ai_workflow_template).performClick()
            review.performClick()
            assertEquals(page.getString(R.string.ai_workflow_busy), stage.text.toString())
            assertSame(other, worker.queue.peek())
            assertTrue(worker.remove(other))
            steps.setText("invalid")
            review.performClick()
            assertEquals(1, worker.queue.size)
            steps.setText(LocalWorkflowExample.steps)
            assertTrue(worker.queue.isEmpty())
            review.performClick()
            assertEquals(1, worker.queue.size)
            release.countDown()
            var attempts = 0
            while (worker.completedTaskCount < 2 && attempts++ < 500) LockSupport.parkNanos(10_000_000L)
            main.idle()
            assertEquals(page.getString(R.string.ai_workflow_ready), stage.text.toString())
            assertEquals(2L, worker.completedTaskCount)
        } finally {
            release.countDown()
            controller.pause().stop().destroy()
        }
    }
}
