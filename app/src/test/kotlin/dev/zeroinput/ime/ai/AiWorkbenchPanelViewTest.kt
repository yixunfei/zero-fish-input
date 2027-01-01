package dev.zeroinput.ime.ai

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import androidx.appcompat.widget.SwitchCompat
import dev.zeroinput.ai.api.AiAction
import dev.zeroinput.ai.api.AiAttachment
import dev.zeroinput.ai.api.AiConversation
import dev.zeroinput.ai.api.AiConversationSaveState
import dev.zeroinput.ai.api.AiConversationSummary
import dev.zeroinput.ai.api.AiMessage
import dev.zeroinput.ai.api.AiRole
import dev.zeroinput.ai.api.AiStreamEvent
import dev.zeroinput.ime.R
import dev.zeroinput.ime.localmodel.LocalModels
import dev.zeroinput.ime.ui.AiWorkbenchPanelView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import dev.zeroinput.ime.ui.R as UiR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiWorkbenchPanelViewTest {
    private val context: Context = ContextThemeWrapper(
        RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput_InputMethod)

    @Test fun removingAnAttachmentLeavesOnlyTheVisibleSelectionInTheRequest() {
        val panel = AiWorkbenchPanelView(context)
        val f = AiWorkbenchControllerTest.Fixture(save = false)
        val files = mutableListOf(AiAttachment("text/plain", byteArrayOf(65), "a.txt"),
            AiAttachment("text/plain", byteArrayOf(66), "b.txt"))
        fun refresh() = panel.renderImportedContent(false, files.map { it.displayName })
        fun removeButton(name: String) = descendants(panel).filterIsInstance<MaterialButton>().single {
            it.text.toString() == context.getString(UiR.string.ai_remove_attachment, name)
        }
        panel.onRemoveAttachment = { files.removeAt(it).bytes.fill(0); refresh() }
        refresh()
        panel.renderLocalModelMode(true)
        val viewport = removeButton("a.txt").parent.parent as View
        assertEquals(View.GONE, viewport.visibility)
        panel.renderLocalModelMode(false)
        assertEquals(View.VISIBLE, viewport.visibility)
        removeButton("a.txt").performClick()
        assertEquals(View.VISIBLE, viewport.visibility)
        f.controller.submit(AiAction.ASK, "question", null, files)
        assertEquals(listOf("b.txt"), f.provider.requests.single().attachments.map { it.displayName })
        removeButton("b.txt").performClick()
        assertEquals(View.GONE, viewport.visibility)
        f.controller.submit(AiAction.ASK, "next", null, files)
        assertTrue(f.provider.requests.last().attachments.isEmpty())
    }

    @Test fun historyEditsAndRejectedDeletesKeepTheLastAnswerReadOnly() {
        for (conflict in listOf(true, false)) {
            val panel = AiWorkbenchPanelView(context)
            val f = AiWorkbenchControllerTest.Fixture(render = panel::render, renderConversation = panel::renderConversation)
            val saved = AiConversation(title = "fixture", messages = listOf(
                AiMessage(AiRole.USER, "question"), AiMessage(AiRole.ASSISTANT, "answer")))
            assertTrue(f.repository.upsert(saved))
            val row = f.target()
            assertTrue(f.controller.selectConversation(row.id))
            f.flush()
            fun assertReadOnly() {
                assertEquals("answer", panel.findViewById<TextView>(UiR.id.ai_result_text).text.toString())
                assertFalse(panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled)
                assertTrue(f.controller.consumeResult { error("Read-only preview committed") } == null)
            }
            assertReadOnly()
            for (include in listOf(false, true)) {
                assertTrue(f.controller.includeHistory(f.controller.contextState.revision, 0, include))
                assertReadOnly()
            }
            if (conflict) assertNotNull(f.repository.rename(row, "renamed", saved)) else f.worker.reject = true
            f.controller.deleteConversation(row)
            f.flush()
            assertEquals(1, if (conflict) f.listConflicts else f.storageFailures)
            assertReadOnly()
        }
    }

    @Test fun emptyDraftShowsTheSelectedTaskWithoutSendingOrFillingTheDraft() {
        val panel = AiWorkbenchPanelView(context)
        panel.setEditing(true)
        val draft = panel.findViewById<TextView>(UiR.id.ai_draft_text)
        val buttons = descendants(panel).filterIsInstance<MaterialButton>()
        val submit = buttons.single { it.text == context.getString(UiR.string.ai_submit) }
        val cancelRename = buttons.single { it.text == context.getString(UiR.string.ai_rename_cancel) }
        assertEquals(View.GONE, cancelRename.visibility)
        var sends = 0
        panel.onSubmit = { _, _, _ -> sends++ }
        val hints = listOf(UiR.string.ai_action_ask, UiR.string.ai_action_plan, UiR.string.ai_action_polish,
            UiR.string.ai_action_rewrite, UiR.string.ai_action_translate).map { label ->
            buttons.single { it.text == context.getString(label) }.performClick()
            assertTrue(draft.text.isEmpty() && !submit.isEnabled)
            draft.hint.toString()
        }
        assertEquals(5, hints.distinct().size)
        panel.renderRenaming(true)
        assertEquals(View.VISIBLE, cancelRename.visibility)
        assertFalse(draft.hint.toString() in hints)
        panel.renderRenaming(false)
        assertEquals(hints.last(), draft.hint.toString())
        panel.reset()
        assertEquals(hints.first(), draft.hint.toString())
        assertEquals(View.GONE, cancelRename.visibility)
        assertEquals(0, sends)
    }

    @Test fun keyboardOnlyOffersRenameWhenTheAnswerIsIdleAndSaved() {
        val panel = AiWorkbenchPanelView(context)
        val row = AiConversationSummary("one", "Public fixture", 1)
        val renames = mutableListOf<AiConversationSummary>()
        panel.onConversationRename = { renames += it }
        panel.renderHistoryStatus(true, false, false)
        panel.renderConversations(listOf(row))
        fun button(label: Int) = descendants(panel).filterIsInstance<MaterialButton>().single {
            it.text.toString() == context.getString(label)
        }
        val stale = button(UiR.string.ai_conversation_rename)
        panel.render(AiStreamEvent.Started)
        button(UiR.string.ai_conversations_title).performClick()
        stale.performClick()
        assertTrue(renames.isEmpty())
        button(UiR.string.ai_conversation_rename).performClick()
        assertTrue(renames.isEmpty())
        panel.renderSaveState(AiConversationSaveState.SAVING)
        panel.render(AiStreamEvent.Completed("reply"))
        for (state in listOf(AiConversationSaveState.SAVING, AiConversationSaveState.WAITING,
                AiConversationSaveState.UNSAVED)) {
            panel.renderSaveState(state)
            val rename = button(UiR.string.ai_conversation_rename)
            assertFalse(rename.isEnabled)
            rename.performClick()
        }
        assertTrue(renames.isEmpty())
        panel.renderSaveState(AiConversationSaveState.IDLE)
        button(UiR.string.ai_conversation_rename).performClick()
        assertEquals(listOf(row), renames)
    }

    @Test fun localKeyboardHidesAndRejectsRemoteControlsUntilTheModeChanges() {
        val panel = AiWorkbenchPanelView(context)
        var requests = 0
        panel.onReasoningModeChanged = { requests++ }
        panel.onDeviceAgent = { requests++ }
        val buttons = descendants(panel).filterIsInstance<MaterialButton>().filter {
            it.text.toString() in listOf(context.getString(UiR.string.ai_reasoning_default),
                context.getString(UiR.string.ai_device_agent_open_task))
        }
        assertEquals(2, buttons.size)
        panel.renderLocalModelMode(true)
        buttons.forEach { assertEquals(View.GONE, it.visibility); it.performClick() }
        assertEquals(0, requests)
        panel.renderLocalModelMode(false)
        buttons.forEach { assertEquals(View.VISIBLE, it.visibility); it.performClick() }
        assertEquals(2, requests)
    }

    @Test fun choosingSectionsFromEditingOrContextOpensTheAnswerAndInsertsOnlyTheSelection() {
        for (edit in listOf(true, false)) {
            val panel = AiWorkbenchPanelView(context)
            val inserts = mutableListOf<Insert>()
            panel.onInsert = { text, thinking, sections -> inserts += Insert(text, thinking, sections) }
            val answer = "first\n\nsecond"
            panel.render(AiStreamEvent.Completed(answer))
            if (edit) panel.setEditing(true) else descendants(panel).filterIsInstance<MaterialButton>()
                .single { it.text == context.getString(UiR.string.ai_context_title) }.performClick()
            panel.findViewById<View>(UiR.id.ai_result_sections_toggle).performClick()
            val sections = panel.findViewById<View>(UiR.id.ai_result_sections)
            generateSequence(sections) { it.parent as? View }.forEach { assertEquals(View.VISIBLE, it.visibility) }
            val insert = panel.findViewById<View>(UiR.id.ai_insert_result)
            assertFalse(insert.isEnabled)
            descendants(sections).filterIsInstance<MaterialCheckBox>().single { it.text == "second" }.performClick()
            assertTrue(insert.isEnabled)
            insert.performClick()
            assertEquals(listOf(Insert(answer, false, listOf(1))), inserts)
        }
    }

    @Test fun openingDeviceTaskRetiresPageSelectionAndRejectsLatePageResultsOrTimeouts() {
        for (response in listOf(null, listOf("late page"))) {
            val panel = AiWorkbenchPanelView(context)
            var cancelled = 0
            val tasks = mutableListOf<String>()
            panel.onPageCancelled = { cancelled++ }
            panel.onPageSelected = { error("Page selection replaced a device task") }
            panel.onDeviceAgentTaskSubmitted = { tasks.add(it) }
            panel.renderPage(null, incomplete = false, loading = true)
            panel.setDeviceAgentMode(true)
            assertEquals(1, cancelled)
            panel.renderDraft("task")
            panel.renderPage(response, incomplete = false, loading = false)
            val start = descendants(panel).filterIsInstance<MaterialButton>().single {
                it.text == context.getString(UiR.string.ai_device_agent_start)
            }
            assertTrue(start.isEnabled)
            start.performClick()
            assertEquals(listOf("task"), tasks)
        }
    }

    @Test fun aModelMenuOpenedBeforeSavingCannotSwitchModelsOrModesEvenAfterTheSaveFinishes() {
        val page = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = page.get().apply { setTheme(R.style.Theme_ZeroInput) }
            val panel = AiWorkbenchPanelView(activity)
            activity.setContentView(panel)
            panel.renderModels(listOf("current", "alternative"), "current")
            var switches = 0
            panel.onModelSelected = { switches++ }
            panel.onModelModeSelected = { switches++ }
            val model = panel.findViewById<View>(UiR.id.ai_model_button)
            assertTrue(model.performClick())
            val popup = checkNotNull(shadowOf(activity.application).latestPopupWindow)
            val list = descendants(popup.contentView).filterIsInstance<ListView>().single()
            val click = checkNotNull(list.onItemClickListener)
            for (state in listOf(AiConversationSaveState.SAVING, AiConversationSaveState.WAITING,
                    AiConversationSaveState.UNSAVED, AiConversationSaveState.IDLE)) {
                panel.renderSaveState(state)
                assertEquals(state == AiConversationSaveState.IDLE, model.isEnabled)
                assertFalse(popup.isShowing)
                for (position in listOf(1, 2)) {
                    click.onItemClick(list, View(activity), position, list.getItemIdAtPosition(position))
                }
                assertEquals(0, switches)
                assertFalse(panel.editing)
            }
        } finally {
            page.pause().stop().destroy()
        }
    }

    @Test fun switchingToAnEnabledLocalRouteCannotDiscardAPendingOrFailedSave() {
        LocalModels(context).use { models ->
            val f = AiWorkbenchControllerTest.Fixture(localModels = models)
            f.store.failWrite = true
            f.controller.submit(AiAction.ASK, "question", null)
            f.provider.emit(AiStreamEvent.Completed("answer"))
            f.ui.drain()
            assertFalse(f.controller.selectMode(true))
            f.controller.newConversation()
            assertFalse(f.controller.selectMode(true))
            f.flush()
            assertEquals(AiConversationSaveState.UNSAVED, f.saves.last())
            assertFalse(f.controller.selectMode(true))
            assertEquals("answer", f.controller.consumeResult { true })
        }
    }

    @Test fun deviceTaskCannotCancelAPendingSaveEvenThroughAnOldClickListener() {
        val panel = AiWorkbenchPanelView(context)
        val f = AiWorkbenchControllerTest.Fixture()
        val button = descendants(panel).filterIsInstance<MaterialButton>().single {
            it.text == context.getString(UiR.string.ai_device_agent_open_task)
        }
        var opened = 0
        panel.onDeviceAgent = { f.controller.stop(); opened++ }
        f.controller.submit(AiAction.ASK, "first", null)
        f.provider.emit(AiStreamEvent.Completed("answer"))
        f.ui.drain()
        panel.renderSaveState(f.saves.last())
        assertFalse(button.isEnabled)
        button.performClick()
        f.controller.newConversation()
        panel.renderSaveState(f.saves.last())
        assertFalse(button.isEnabled)
        button.performClick()
        assertEquals(0, opened)
        f.flush()
        assertEquals(1, f.store.writes)
        panel.renderSaveState(f.saves.last())
        assertTrue(button.isEnabled)
        button.performClick()
        assertEquals(1, opened)
    }

    @Test fun longAnswerScrollsSelectsAndInsertsWholeOrChosenSectionsWithoutReasoning() {
        val panel = AiWorkbenchPanelView(context)
        val inserts = mutableListOf<Insert>()
        val thinkingChanges = mutableListOf<Boolean>()
        panel.onInsert = { text, includeThinking, sections -> inserts += Insert(text, includeThinking, sections) }
        panel.onThinkingVisibilityChanged = thinkingChanges::add
        val answer = (1..24).joinToString("\n\n") { "section $it" }
        val reasoning = "separate reasoning fixture"
        panel.render(AiStreamEvent.Completed(answer, reasoning))
        measure(panel)

        val result = panel.findViewById<TextView>(UiR.id.ai_result_text)
        assertTrue(result.isTextSelectable)
        assertTrue(panel.findViewById<ScrollView>(UiR.id.ai_result_viewport).canScrollVertically(1))
        val thoughtSwitch = panel.findViewById<SwitchCompat>(UiR.id.ai_thinking_toggle)
        val thoughtText = panel.findViewById<TextView>(UiR.id.ai_thinking_text)
        assertTrue(thoughtSwitch.isChecked)
        assertEquals(View.VISIBLE, thoughtText.visibility)
        assertTrue(thoughtText.text.toString().contains(reasoning))

        thoughtSwitch.performClick()
        assertFalse(thoughtSwitch.isChecked)
        assertEquals(View.GONE, thoughtText.visibility)
        assertEquals(listOf(false), thinkingChanges)
        thoughtSwitch.performClick()
        assertTrue(thoughtSwitch.isChecked)
        assertEquals(View.VISIBLE, thoughtText.visibility)

        panel.findViewById<MaterialButton>(UiR.id.ai_insert_result).performClick()
        assertEquals(Insert(answer, false, null), inserts.single())

        panel.findViewById<MaterialButton>(UiR.id.ai_result_sections_toggle).performClick()
        val sections = panel.findViewById<View>(UiR.id.ai_result_sections)
        assertNotNull(sections)
        assertEquals(View.VISIBLE, sections.visibility)
        val chosen = descendants(sections).filterIsInstance<MaterialCheckBox>().single { it.text == "section 12" }
        chosen.performClick()
        panel.findViewById<MaterialButton>(UiR.id.ai_insert_result).performClick()
        assertEquals(Insert(answer, false, listOf(11)), inserts.last())
    }

    private fun measure(view: View) {
        val density = view.resources.displayMetrics.density
        val width = (360 * density).toInt()
        val height = (520 * density).toInt()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)
    }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    private data class Insert(val text: String, val includeThinking: Boolean, val sections: List<Int>?)
}
