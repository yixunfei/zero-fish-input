package dev.zeroinput.ime.ai

import android.view.ViewGroup
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiConversationSummary
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ui.AiAssistantPanelView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class AiRenameQueueTest {
    @Test fun delayedRenameActionCannotDiscardPausedMessagesButChangingChatsDoes() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val page = Robolectric.buildActivity(AiAssistantActivity::class.java).setup()
        try {
            val activity = page.get()
            val panel = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as AiAssistantPanelView
            val row = AiConversationSummary("one", "Fixture", 1)
            var cancellations = 0
            // Keep the real activity callbacks and queue, with an offline submitter that never finishes.
            val queue = AiChatQueue({ true }, { false }, {}, { cancellations++ }) { _, _ -> }
            activity.javaClass.getDeclaredField("queue\$delegate").apply {
                isAccessible = true
                set(activity, lazyOf(queue))
            }
            panel.renderHistoryStatus(true, false, false)
            panel.renderConversations(listOf(row))
            panel.onConversationRename(row)
            val dialog = checkNotNull(ShadowDialog.getLatestDialog())
            assertTrue(dialog.isShowing)
            dialog.cancel()
            assertEquals(0, cancellations)

            val active = AiChatQueue.Message(AiAction.ASK, "active", null)
            val pending = AiChatQueue.Message(AiAction.ASK, "pending", null)
            assertTrue(queue.send(active))
            assertTrue(queue.send(pending))
            queue.failed()
            panel.onConversationRename(row)
            assertFalse(ShadowDialog.getLatestDialog().isShowing)
            assertTrue(queue.paused)
            assertSame(pending, queue.remove(1))
            assertEquals(0, cancellations)
            // Publish after onStart so its asynchronous settings read cannot replace the offline fixture.
            val graph = (app as ZeroInputApplication).graph
            val state = graph.javaClass.getDeclaredField("aiConfigurationState").apply { isAccessible = true }
                .get(graph) as AiConfigurationState
            assertTrue(state.publish(state.revoke(), dev.zeroinput.userdata.AiConfiguration(
                enabled = true, saveConversations = true), explicitControl = true))
            assertTrue(graph.aiConfigurationSnapshot()?.saveConversations == true)
            panel.onConversationSelected(row.id)
            assertFalse(queue.hasEntries)
            assertEquals(1, cancellations)
        } finally {
            page.pause().stop().destroy()
        }
    }
}
