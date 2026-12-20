package dev.zeroinput.ime.ai

import android.content.Intent
import android.widget.TextView
import dev.zeroinput.ai.api.AiAttachment
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class AiComposeRetryTest {
    @Test fun rejectedReadReleasesSignalAndTheNextPickerCanBeCancelled() {
        val type = AiComposeActivity::class.java
        val page = Robolectric.buildActivity(type, Intent(AiComposeActivity.ACTION_PICK)).setup()
        val activity = page.get()
        val graph = (activity.application as ZeroInputApplication).graph
        val executor = graph.javaClass.getDeclaredField("aiDocumentExecutor").apply { isAccessible = true }
        val previous = executor.get(graph)
        try {
            executor.set(graph, java.util.concurrent.Executors.newSingleThreadExecutor().apply { shutdown() })
            val add = type.getDeclaredField("add").apply { isAccessible = true }.get(activity) as TextView
            val confirm = type.getDeclaredField("confirm").apply { isAccessible = true }.get(activity) as TextView
            val shadow = org.robolectric.Shadows.shadowOf(activity)
            add.performClick()
            val first = shadow.nextStartedActivityForResult
            assertFalse(confirm.isEnabled)
            add.performClick()
            assertNull(shadow.nextStartedActivityForResult)
            activity.activityResultRegistry.dispatchResult(first.requestCode, android.app.Activity.RESULT_OK,
                Intent().setData(android.net.Uri.parse("content://fixture/file")))
            assertTrue(add.isEnabled && confirm.isEnabled)
            assertNull(type.getDeclaredField("readSignal").apply { isAccessible = true }.get(activity))
            add.performClick()
            val second = shadow.nextStartedActivityForResult
            activity.activityResultRegistry.dispatchResult(second.requestCode, android.app.Activity.RESULT_CANCELED, null)
            assertTrue(add.isEnabled && confirm.isEnabled)
        } finally {
            executor.set(graph, previous)
            page.pause().stop().destroy()
        }
    }

    @Test fun successAfterRepeatedReadFailuresClearsTheMessage() {
        val type = AiComposeActivity::class.java
        val page = Robolectric.buildActivity(type, Intent(AiComposeActivity.ACTION_PICK)).setup()
        val activity = page.get()
        try {
            val deliver = type.getDeclaredMethod("deliverAttachment", AiAttachment::class.java, Long::class.javaPrimitiveType)
                .apply { isAccessible = true }
            val status = type.getDeclaredField("status").apply { isAccessible = true }.get(activity) as TextView
            repeat(2) {
                deliver.invoke(activity, null, 0L)
                assertEquals(activity.getString(R.string.ai_attachment_failed), status.text)
            }
            val value = AiAttachment("text/plain", "fixture".toByteArray(), "fixture.txt")
            deliver.invoke(activity, value, 0L)
            assertEquals("", status.text.toString())
            val rows = type.getDeclaredField("attachmentRows").apply { isAccessible = true }.get(activity) as android.widget.LinearLayout
            assertEquals(1, rows.childCount)
        } finally { page.pause().stop().destroy() }
    }
}
