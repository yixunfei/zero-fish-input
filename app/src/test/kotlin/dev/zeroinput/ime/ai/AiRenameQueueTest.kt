package dev.zeroinput.ime.ai

import android.view.ViewGroup
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiConversation
import dev.zeroinput.ai.api.AiConversationSummary
import dev.zeroinput.ai.api.AiMessage
import dev.zeroinput.ai.api.AiRole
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
    @Test fun cancellingRolesSkillsAndCompactionPreservesPausedPromptsWithoutAnotherSend() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val page = Robolectric.buildActivity(AiAssistantActivity::class.java).setup()
        try {
            val activity = page.get()
            val panel = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as AiAssistantPanelView
            val fixture = AiWorkbenchControllerTest.Fixture(standalone = true)
            val chat = AiConversation(title = "Fixture", messages = listOf(
                AiMessage(AiRole.USER, "Earlier"), AiMessage(AiRole.ASSISTANT, "Answer"),
                AiMessage(AiRole.USER, "Later"), AiMessage(AiRole.ASSISTANT, "Reply"),
            ))
            assertTrue(fixture.repository.upsert(chat))
            assertTrue(fixture.controller.selectConversation(chat.id))
            fixture.flush()
            assertTrue(fixture.controller.canCompact)
            var sends = 0
            val queue = AiChatQueue({ true }, { false }, { sends++ }, {}) { _, _ -> }
            activity.javaClass.getDeclaredField("queue\$delegate").apply {
                isAccessible = true
                set(activity, lazyOf(queue))
            }
            activity.javaClass.getDeclaredField("workbench\$delegate").apply {
                isAccessible = true
                set(activity, lazyOf(fixture.controller))
            }
            val first = AiChatQueue.Message(AiAction.ASK, "first", null)
            val second = AiChatQueue.Message(AiAction.ASK, "second", null)
            assertTrue(queue.send(first))
            assertTrue(queue.send(second))
            queue.failed()
            for (open in listOf(panel.onContextLibrary, panel.onSkills, panel.onCompact)) {
                open()
                val dialog = checkNotNull(ShadowDialog.getLatestDialog())
                assertTrue(dialog.isShowing)
                dialog.cancel()
                assertTrue(queue.paused)
            }
            assertSame(first, queue.remove(0))
            assertSame(second, queue.remove(0))
            assertEquals(1, sends)
            assertTrue(fixture.provider.requests.isEmpty())
        } finally {
            page.pause().stop().destroy()
        }
    }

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
