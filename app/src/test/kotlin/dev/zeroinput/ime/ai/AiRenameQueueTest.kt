package dev.zeroinput.ime.ai

import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiCompactionProposal
import dev.zeroinput.ai.api.AiConversation
import dev.zeroinput.ai.api.AiConversationSummary
import dev.zeroinput.ai.api.AiLimits
import dev.zeroinput.ai.api.AiMessage
import dev.zeroinput.ai.api.AiRole
import dev.zeroinput.ai.api.AiStreamEvent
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
import dev.zeroinput.ime.ui.R as UiR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class AiRenameQueueTest {
    private fun withAssistant(test: (AiAssistantActivity, AiAssistantPanelView) -> Unit) {
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        app.graph.settings.localAiEnabled = true
        val page = Robolectric.buildActivity(AiAssistantActivity::class.java).setup().windowFocusChanged(true)
        try {
            val activity = page.get()
            val state = app.graph.javaClass.getDeclaredField("aiConfigurationState").apply { isAccessible = true }
                .get(app.graph) as AiConfigurationState
            assertTrue(state.publish(state.revoke(), dev.zeroinput.userdata.AiConfiguration(
                enabled = true, saveConversations = true), explicitControl = true))
            val panel = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as AiAssistantPanelView
            test(activity, panel)
        } finally {
            page.pause().stop().destroy()
        }
    }

    private fun dialog() = (ShadowDialog.getLatestDialog() as AlertDialog).also { assertTrue(it.isShowing) }

    @Test fun stopOnlyPausesPendingPromptsWhileAnAnswerIsSavingOrWaitingToSwitch() = withAssistant { page, panel ->
        for (written in listOf(false, true)) for (waiting in listOf(false, true)) {
            val f = AiWorkbenchControllerTest.Fixture(standalone = true, render = panel::render)
            val queue = AiChatQueue({ true }, { false },
                { f.controller.submit(it.action, it.text, it.target) }, f.controller::stop) { pending, busy ->
                panel.renderQueue(pending.map { it.text }, busy)
            }
            page.bindOfflineChat(queue, f.controller)
            assertTrue(queue.send(AiChatQueue.Message(AiAction.ASK, "first", null)))
            assertTrue(queue.send(AiChatQueue.Message(AiAction.ASK, "second", null)))
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.ui.drain()
            queue.answered()
            var switched = false
            if (waiting) f.controller.newConversation { switched = true }
            if (written) f.worker.drain()
            panel.renderSaveState(f.saves.last())
            val stop = panel.findViewById<android.view.View>(UiR.id.ai_assistant_stop)
            assertTrue(stop.isEnabled && stop.performClick())
            assertFalse(stop.isEnabled)
            assertTrue(queue.paused)
            assertTrue(f.controller.savingAnswer)
            f.flush()
            assertEquals(1, f.store.writes)
            assertEquals(waiting, switched)
            assertEquals("second", queue.remove(0)?.text)
            assertEquals(1, f.provider.requests.size)
        }
    }

    @Test fun leavingForAnotherChatToolRequiresConfirmationAndCancelPreservesTheDraft() = withAssistant { page, panel ->
        val draft = panel.findViewById<EditText>(UiR.id.ai_assistant_prompt)
        draft.setText("public draft")
        for (open in listOf(panel.onLocalProgram, panel.onLocalWorkflow, panel.onDeviceAgent, panel.onToolTask,
                panel.onSettings, panel.onLocalModelSettings)) {
            open()
            assertNull(shadowOf(page).nextStartedActivity)
            val prompt = dialog()
            prompt.cancel()
            prompt.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick()
            assertNull(shadowOf(page).nextStartedActivity)
            assertEquals("public draft", draft.text.toString())
        }
        panel.onDeviceAgent()
        dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertNotNull(shadowOf(page).nextStartedActivity)
    }

    @Test fun failedPromptsAloneRequireConfirmationBeforeLeavingChat() = withAssistant { page, panel ->
        val f = AiWorkbenchControllerTest.Fixture(standalone = true)
        val queue = AiChatQueue({ true }, { false }, {}, f.controller::stop) { _, _ -> }
        page.bindOfflineChat(queue, f.controller)
        queue.send(AiChatQueue.Message(AiAction.ASK, "retry", null))
        queue.failed()
        panel.onDeviceAgent()
        dialog().cancel()
        assertNull(shadowOf(page).nextStartedActivity)
        assertEquals("retry", queue.remove(0)?.text)
    }

    @Test fun changingRoutesInEitherDirectionOnlyDiscardsTheDraftAfterConfirmation() = withAssistant { page, panel ->
        val graph = (page.application as ZeroInputApplication).graph
        val f = AiWorkbenchControllerTest.Fixture(standalone = true, localModels = graph.localModels)
        page.bindOfflineChat(AiChatQueue({ true }, { false }, {}, f.controller::stop) { _, _ -> }, f.controller)
        val draft = panel.findViewById<EditText>(UiR.id.ai_assistant_prompt)
        for (local in listOf(true, false)) {
            draft.setText("private draft")
            panel.onModelModeSelected(local)
            dialog().cancel()
            assertEquals(!local, f.controller.localMode)
            assertEquals("private draft", draft.text.toString())
            panel.onModelModeSelected(local)
            dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(local, f.controller.localMode)
            assertTrue(draft.text.isEmpty())
            assertTrue(f.provider.requests.isEmpty())
        }
    }

    @Test fun invalidTitlesAndStaleRowsKeepTheRenameDraftUntilASuccessfulSave() = withAssistant { page, panel ->
        val f = AiWorkbenchControllerTest.Fixture(standalone = true)
        page.bindOfflineChat(AiChatQueue({ true }, { false }, {}, f.controller::stop) { _, _ -> }, f.controller)
        f.repository.upsert(AiConversation(title = "original"))
        val limit = "x".repeat(AiLimits.MAX_TITLE_CHARS - 2) + "😀"
        for (conflict in listOf(true, false)) {
            val row = f.target()
            panel.onConversationRename(row)
            val prompt = dialog()
            val input = (checkNotNull(prompt.window).decorView as ViewGroup).descendants.filterIsInstance<EditText>().single()
            val save = prompt.getButton(AlertDialog.BUTTON_POSITIVE)
            input.setText("  ")
            save.performClick()
            assertTrue(prompt.isShowing && input.error != null)
            input.setText("keep")
            input.text.replace(0, 4, limit + "x")
            save.performClick()
            assertTrue(prompt.isShowing && input.error != null)
            assertEquals("keep", input.text.toString())
            assertTrue(f.worker.pending.isEmpty())
            input.setText(limit)
            if (conflict) f.repository.rename(row, "another edit")
            save.performClick()
            assertTrue(prompt.isShowing)
            f.flush()
            assertEquals(conflict, prompt.isShowing)
            if (conflict) {
                assertEquals(limit, input.text.toString())
                assertNotNull(input.error)
                assertEquals("another edit", f.target().title)
                prompt.cancel()
            } else assertEquals(limit, f.target().title)
        }
    }

    @Test fun staleModelSelectionCannotCancelAStandaloneSaveOrClearPendingPrompts() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val page = Robolectric.buildActivity(AiAssistantActivity::class.java).setup()
        try {
            val activity = page.get()
            val panel = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as AiAssistantPanelView
            val fixture = AiWorkbenchControllerTest.Fixture(standalone = true)
            fixture.profile = fixture.profile.copy(models = listOf("fixture-model", "alternative"))
            val chat = fixture.controller
            val queue = AiChatQueue({ true }, { false }, { chat.submit(it.action, it.text, it.target) },
                chat::stop) { _, _ -> }
            activity.bindOfflineChat(queue, chat)
            panel.ready("Ready", true, false)
            panel.renderModels(fixture.profile.models, fixture.profile.selectedModel)
            val model = panel.descendants.filterIsInstance<TextView>().single {
                it.text == panel.context.getString(UiR.string.ai_current_model, fixture.profile.selectedModel)
            }
            val later = AiChatQueue.Message(AiAction.ASK, "later", null)
            assertTrue(queue.send(AiChatQueue.Message(AiAction.ASK, "now", null)))
            assertTrue(queue.send(later))
            fixture.provider.emit(AiStreamEvent.Completed("reply"))
            fixture.ui.drain()
            panel.renderSaveState(fixture.saves.last())
            assertFalse(model.isEnabled)
            panel.onModelSelected("alternative")
            assertTrue(queue.busy)
            assertSame(later, queue.remove(0))
            fixture.flush()
            assertEquals(1, fixture.store.writes)
        } finally {
            page.pause().stop().destroy()
        }
    }

    @Test fun staleUndoDuringStreamingLeavesTheCurrentQuestionAndItsQueuedFollowUpIntact() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        val page = Robolectric.buildActivity(AiAssistantActivity::class.java).setup()
        try {
            val activity = page.get()
            val panel = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as AiAssistantPanelView
            lateinit var chat: AiWorkbenchController
            val fixture = AiWorkbenchControllerTest.Fixture(save = false, standalone = true, render = panel::render,
                renderContext = {
                    panel.renderContext(it)
                    panel.compactionState(chat.canCompact, chat.canUndoCompaction)
                })
            chat = fixture.controller
            val queue = AiChatQueue({ true }, { fixture.ui.execute(it); true },
                { chat.submit(it.action, it.text, it.target) }, chat::stop) { items, busy ->
                panel.renderQueue(items.map { it.text }, busy)
            }
            activity.bindOfflineChat(queue, chat)
            repeat(3) {
                chat.submit(AiAction.ASK, "question $it", null)
                fixture.provider.emit(AiStreamEvent.Completed("reply $it"))
                fixture.flush()
            }
            val proposals = mutableListOf<Result<AiCompactionProposal>>()
            assertTrue(chat.requestCompaction(chat.contextState.revision, proposals::add))
            fixture.provider.emit(AiStreamEvent.Completed("Short summary"))
            fixture.flush()
            assertTrue(chat.applyCompaction(proposals.single().getOrThrow()))
            val undo = panel.descendants.filterIsInstance<TextView>().single {
                it.text == panel.context.getString(UiR.string.ai_workspace_undo)
            }
            assertTrue(undo.isEnabled)
            val delayedClick = panel.onUndoCompaction
            assertTrue(queue.send(AiChatQueue.Message(AiAction.ASK, "current", null)))
            assertFalse(undo.isEnabled)
            val later = AiChatQueue.Message(AiAction.ASK, "later", null)
            assertTrue(queue.send(later))
            fixture.provider.emit(AiStreamEvent.Delta("partial"))
            fixture.flush()
            val cancellations = fixture.provider.cancellations
            delayedClick()
            assertTrue(queue.busy)
            assertSame(later, queue.remove(0))
            assertEquals(cancellations, fixture.provider.cancellations)
            fixture.provider.emit(AiStreamEvent.Completed("complete"))
            fixture.flush()
            assertEquals("complete", chat.contextState.messages.last().content)
        } finally {
            page.pause().stop().destroy()
        }
    }

    private fun AiAssistantActivity.bindOfflineChat(queue: AiChatQueue, chat: AiWorkbenchController) {
        javaClass.getDeclaredField("queue\$delegate").apply {
            isAccessible = true
            set(this@bindOfflineChat, lazyOf(queue))
        }
        javaClass.getDeclaredField("workbench\$delegate").apply {
            isAccessible = true
            set(this@bindOfflineChat, lazyOf(chat))
        }
    }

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
            activity.bindOfflineChat(queue, fixture.controller)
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
