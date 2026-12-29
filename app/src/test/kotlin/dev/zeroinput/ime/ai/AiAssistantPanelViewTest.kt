package dev.zeroinput.ime.ai

import android.app.Application
import android.content.res.Configuration
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ui.AiAssistantPanelView
import dev.zeroinput.ime.ui.AiContextCommand
import dev.zeroinput.ime.ui.AiWorkbenchPanelView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.zeroinput.ime.ui.R as UiR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiAssistantPanelViewTest {
    @Test fun aRejectedPasteCannotBeSentOrInterruptTheCurrentAnswerWithAPartialQuestion() {
        val assistant = panel()
        assistant.ready("Ready", true, true)
        assistant.renderQueue(listOf("pending"), busy = true)
        val prompt = assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt)
        assistant.onSubmit = { _, _, _ -> fail() }
        assistant.onInterrupt = { _, _, _ -> fail() }
        val tooLong = "x".repeat(AiLimits.MAX_INPUT_CHARS) + " only preview"
        for (id in listOf(UiR.id.ai_assistant_send, UiR.id.ai_assistant_interrupt)) {
            prompt.text.append(tooLong)
            assertTrue(prompt.text.isEmpty())
            assertEquals(assistant.context.getString(UiR.string.ai_draft_too_long, AiLimits.MAX_INPUT_CHARS),
                prompt.error.toString())
            assistant.findViewById<View>(id).performClick()
        }
    }

    @Test fun overlongLocalDraftStaysEditableWhenSendingOrInterrupting() {
        val assistant = panel()
        assistant.ready("Ready", true, true)
        assistant.renderLocalModelMode(true)
        assistant.renderQueue(listOf("pending"), busy = true)
        val prompt = assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt)
        val limit = LocalTextRequest.MAX_DRAFT_CHARS
        val draft = "x".repeat(limit + 1)
        val sent = mutableListOf<Int>()
        assistant.onSubmit = { _, input, _ -> sent += input.length }
        assistant.onInterrupt = { _, input, _ -> sent += input.length }
        for (id in listOf(UiR.id.ai_assistant_send, UiR.id.ai_assistant_interrupt)) {
            prompt.setText(draft)
            assistant.findViewById<View>(id).performClick()
            assertEquals(draft, prompt.text.toString())
            assertEquals(assistant.context.getString(UiR.string.ai_local_draft_too_long, limit), prompt.error.toString())
        }
        assertTrue(sent.isEmpty())
        prompt.setText(draft.take(limit))
        assistant.findViewById<View>(UiR.id.ai_assistant_interrupt).performClick()
        assistant.renderLocalModelMode(false)
        prompt.setText(draft)
        assistant.findViewById<View>(UiR.id.ai_assistant_send).performClick()
        assertEquals(listOf(limit, limit + 1), sent)
    }

    @Test fun loadingAndMissingHistoryKeepBothDraftsEditableUntilADestinationIsReady() {
        val assistant = panel()
        val keyboard = AiWorkbenchPanelView(assistant.context)
        val draft = assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt)
        val send = assistant.findViewById<MaterialButton>(UiR.id.ai_assistant_send)
        val keyboardSend = descendants(keyboard).filterIsInstance<MaterialButton>().single {
            it.text == keyboard.context.getString(UiR.string.ai_submit)
        }
        for (state in listOf(AiConversationLoadState.LOADING, AiConversationLoadState.FAILED)) {
            assistant.renderLoadState(state)
            keyboard.renderLoadState(state)
            assistant.ready("Ready", true, true)
            assertTrue(draft.isEnabled)
            draft.setText("draft")
            keyboard.renderDraft("draft")
            assertFalse(send.isEnabled)
            assertFalse(keyboardSend.isEnabled)
        }
        val failure = assistant.context.getString(UiR.string.ai_chat_load_failed)
        for (view in listOf(assistant, keyboard)) {
            assertTrue(descendants(view).filterIsInstance<TextView>().any { it.text.toString() == failure })
        }
        assistant.renderLoadState(AiConversationLoadState.IDLE)
        keyboard.renderLoadState(AiConversationLoadState.IDLE)
        assertTrue(send.isEnabled)
        assertTrue(keyboardSend.isEnabled)
        assertEquals("draft", draft.text.toString())
    }

    @Test fun waitingForASwitchBlocksBothSendCallbacksAndPreservesTheDraft() {
        val assistant = panel()
        val keyboard = AiWorkbenchPanelView(assistant.context)
        assistant.ready("Ready", true, true)
        assistant.onSubmit = { _, _, _ -> fail() }
        keyboard.onSubmit = { _, _, _ -> fail() }
        val prompt = assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt)
        prompt.setText("pending")
        assistant.renderSaveState(AiConversationSaveState.WAITING)
        keyboard.renderSaveState(AiConversationSaveState.WAITING)
        keyboard.renderDraft("pending")
        for (view in listOf(assistant, keyboard)) {
            val send = descendants(view).filterIsInstance<MaterialButton>().single {
                it.text == view.context.getString(UiR.string.ai_submit)
            }
            assertFalse(send.isEnabled)
            send.performClick()
        }
        assertEquals("pending", prompt.text.toString())
        assertEquals("pending", keyboard.findViewById<TextView>(UiR.id.ai_draft_text).text.toString())
    }

    @Test fun aDeferredNewChatKeepsTheDraftAndFailureOffersExplicitDiscardInBothPanels() {
        val assistant = panel()
        val keyboard = AiWorkbenchPanelView(assistant.context)
        val draft = assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt)
        draft.setText("public draft")
        assistant.renderSaveState(AiConversationSaveState.WAITING)
        keyboard.renderSaveState(AiConversationSaveState.WAITING)
        assertFalse(draft.isEnabled)
        assistant.renderSaveState(AiConversationSaveState.UNSAVED)
        keyboard.renderSaveState(AiConversationSaveState.UNSAVED)
        assertTrue(draft.isEnabled)
        assertEquals("public draft", draft.text.toString())
        val discard = assistant.context.getString(UiR.string.ai_discard_and_start)
        assertTrue(descendants(assistant).filterIsInstance<MaterialButton>().any { it.text == discard && it.isEnabled })
        assertTrue(descendants(keyboard).filterIsInstance<MaterialButton>().any { it.contentDescription == discard && it.isEnabled })
    }

    @Test fun waitingOrUnsavedHistoryCannotAcceptASecondActionOrHideEitherList() {
        val assistant = panel()
        val keyboard = AiWorkbenchPanelView(assistant.context)
        val row = AiConversationSummary("one", "Public fixture", 1)
        for (view in listOf(assistant, keyboard)) {
            val renderState = if (view === assistant) assistant::renderSaveState else keyboard::renderSaveState
            fun button(label: String) = descendants(view).filterIsInstance<MaterialButton>().single {
                it.text.toString() == label
            }
            fun command(id: Int) = button(view.context.getString(id))
            if (view === assistant) {
                assistant.renderHistoryStatus(true, false, false)
                assistant.renderConversations(listOf(row))
                assistant.onConversationSelected = { error("Unexpected selection") }
                assistant.onConversationDeleted = { fail() }
            } else {
                keyboard.renderHistoryStatus(true, false, false)
                keyboard.renderConversations(listOf(row))
                keyboard.onConversationSelected = { error("Unexpected selection") }
                keyboard.onConversationDeleted = { fail() }
            }
            command(UiR.string.ai_conversations_title).performClick()
            renderState(AiConversationSaveState.SAVING)
            assertTrue(button(row.title).isEnabled)
            command(UiR.string.ai_delete_conversation).performClick()
            val staleConfirmation = command(UiR.string.ai_confirm_delete)
            val staleSelection = button(row.title)
            for (state in listOf(AiConversationSaveState.WAITING, AiConversationSaveState.UNSAVED)) {
                renderState(state)
                staleConfirmation.performClick()
                staleSelection.performClick()
                val select = button(row.title)
                assertFalse(select.isEnabled)
                assertFalse(command(UiR.string.ai_delete_conversation).isEnabled)
                select.performClick()
                assertEquals(View.VISIBLE, (select.parent as View).visibility)
            }
            renderState(AiConversationSaveState.IDLE)
            assertTrue(button(row.title).isEnabled)
            assertTrue(command(UiR.string.ai_delete_conversation).isEnabled)
            var accepted = false
            if (view === assistant) assistant.onConversationSelected = { accepted }
            else keyboard.onConversationSelected = { accepted }
            val list = button(row.title).parent as View
            button(row.title).performClick()
            assertEquals(View.VISIBLE, list.visibility)
            accepted = true
            button(row.title).performClick()
            assertEquals(View.GONE, list.visibility)
        }
    }

    @Test fun deleteConfirmationIsAccessibleAndIsRevokedByClosingRefreshingAndClearingHistory() {
        val panel = panel()
        val first = AiConversationSummary("one", "Fixture", 1)
        val other = AiConversationSummary("two", "Other", 1)
        val deletes = mutableListOf<AiConversationSummary>()
        panel.onConversationDeleted = { deletes += it }
        panel.renderHistoryStatus(true, false, false)
        panel.renderConversations(listOf(first, other))
        fun button(id: Int) = descendants(panel).filterIsInstance<MaterialButton>().first {
            it.text.toString() == panel.context.getString(id)
        }
        val history = button(UiR.string.ai_conversations_title)
        history.performClick()
        val initial = button(UiR.string.ai_delete_conversation)
        initial.performClick()
        val stale = button(UiR.string.ai_confirm_delete)
        assertTrue(stale.contentDescription.contains(first.title))
        assertNotEquals(initial.contentDescription, stale.contentDescription)
        history.performClick()
        history.performClick()
        stale.performClick()
        button(UiR.string.ai_delete_conversation).performClick()
        val latest = AiConversationSummary("one", first.title, 1)
        panel.renderConversations(listOf(latest, other))
        button(UiR.string.ai_delete_conversation).performClick()
        assertTrue(deletes.isEmpty())
        button(UiR.string.ai_confirm_delete).performClick()
        assertEquals(listOf(latest), deletes)
        panel.clear()
        assertFalse(initial.isShown)
        var reads = 0
        panel.onConversationsRequested = { reads++ }
        history.performClick()
        assertEquals(1, reads)
    }

    @Test fun pausedQueueBlocksRenameAndKeepsPendingMessagesUntilTheQueueIsEmpty() {
        val panel = panel()
        val row = AiConversationSummary("one", "Fixture", 1)
        panel.renderHistoryStatus(true, false, false)
        panel.renderConversations(listOf(row))
        val renames = mutableListOf<AiConversationSummary>()
        panel.onConversationRename = { renames += it }
        fun button(id: Int) = descendants(panel).filterIsInstance<MaterialButton>().first {
            it.text.toString() == panel.context.getString(id)
        }
        button(UiR.string.ai_conversations_title).performClick()
        val oldAction = button(UiR.string.ai_conversation_rename)
        panel.renderQueue(listOf("queued fixture"), busy = false, paused = true)
        oldAction.performClick()
        assertFalse(button(UiR.string.ai_rename_after_queue).isEnabled)
        assertTrue(renames.isEmpty())
        assertTrue(descendants(panel).filterIsInstance<TextView>().any { it.text.contains("queued fixture") })
        panel.renderQueue(emptyList(), busy = false)
        button(UiR.string.ai_conversation_rename).performClick()
        assertEquals(listOf(row), renames)
    }

    private fun descendants(root: View): List<View> = listOf(root) + if (root is android.view.ViewGroup)
        (0 until root.childCount).flatMap { descendants(root.getChildAt(it)) } else emptyList()

    @Test fun aNewPromptAndItsPartialAnswerFollowTheCompletePreviousTurnUntilFailureOrCancellation() {
        val previous = AiConversation(title = "fixture", messages = listOf(
            AiMessage(AiRole.USER, "first prompt"), AiMessage(AiRole.ASSISTANT, "first answer")))
        val panel = panel()
        panel.renderConversation(previous)
        fun texts() = descendants(panel).filterIsInstance<TextView>().joinToString("\n") { it.text }
        for (end in listOf(AiStreamEvent.Cancelled, AiStreamEvent.Failed(AiProviderError.Response("invalid")))) {
            panel.beginTurn("second prompt")
            panel.render(AiStreamEvent.Started)
            panel.render(AiStreamEvent.Delta("partial"))
            val active = texts()
            val positions = listOf("first prompt", "first answer", "second prompt", "partial").map { active.indexOf(it) }
            assertTrue(positions.first() >= 0 && positions.zipWithNext().all { it.first < it.second })
            panel.render(end)
            assertTrue("first answer" in texts())
            assertFalse("partial" in texts() || "second prompt" in texts())
        }
        panel.beginTurn("second prompt")
        panel.render(AiStreamEvent.Started)
        panel.renderConversation(previous.copy(messages = previous.messages + listOf(
            AiMessage(AiRole.USER, "second prompt"), AiMessage(AiRole.ASSISTANT, "second answer"))))
        panel.render(AiStreamEvent.Completed("second answer"))
        for (value in listOf("first answer", "second prompt", "second answer")) {
            assertEquals(1, texts().split(value).size - 1)
        }
        panel.clear()
        assertFalse("first answer" in texts())
    }

    @Test fun localAssistantCannotTriggerReasoningChangesDuringQueuedGeneration() {
        val panel = panel()
        val reasoning = descendants(panel).filterIsInstance<MaterialButton>().first {
            it.text.toString() == panel.context.getString(UiR.string.ai_reasoning_default)
        }
        var changes = 0
        panel.onReasoningChanged = { changes++ }
        panel.renderLocalModelMode(true)
        panel.render(AiStreamEvent.Started)
        panel.renderQueue(listOf("waiting fixture"), true)
        assertEquals(View.GONE, reasoning.visibility)
        reasoning.performClick()
        assertEquals(0, changes)
        panel.renderLocalModelMode(false)
        assertEquals(View.VISIBLE, reasoning.visibility)
        reasoning.performClick()
        assertEquals(1, changes)
    }

    @Test fun unchangedRemoteSelectionRollsBackRejectedCheckboxesInBothPanels() {
        val assistant = panel()
        val keyboard = AiWorkbenchPanelView(assistant.context)
        for (fullByCount in listOf(true, false)) {
            val selected = if (fullByCount) List(12) { AiMessage(AiRole.USER, "q$it") }
                else listOf(AiMessage(AiRole.USER, "q".repeat(AiReference.MAX_CONTEXT_CHARS)))
            for (view in listOf(assistant, keyboard)) {
                val selection = AiContextSelection()
                selection.reset(selected, true)
                selection.append(selected + listOf(AiMessage(AiRole.USER, "more"), AiMessage(AiRole.ASSISTANT, "answer")), 0)
                fun render() {
                    assistant.renderContext(selection.state)
                    keyboard.renderContext(selection.state)
                }
                val change: (AiContextCommand) -> Unit = { command ->
                    check(command is AiContextCommand.History)
                    selection.include(command.revision, command.index, command.included)
                    render()
                }
                assistant.onContextAction = change
                keyboard.onContextAction = change
                render()
                fun boxes() = descendants(view).filterIsInstance<MaterialCheckBox>()
                val extra = boxes().first { it.text.contains("more") }
                extra.performClick()
                assertFalse(extra.isChecked)
                assertEquals(selected, selection.history())
                boxes().first { it.isChecked }.performClick()
                boxes().first { it.text.contains("more") }.performClick()
                val request = AiRequest(null, AiAction.ASK, "fixture", history = selection.history())
                assertEquals("more", request.history.last().content)
                assertEquals(selection.state.selectedHistory, boxes().indices.filter { boxes()[it].isChecked }.toSet())
            }
        }
    }

    @Test fun fullContextPreviewIncludesSelectedRoleAndMemoryAndDoesNotCallItEmpty() {
        val panel = panel()
        val role = AiPersona("id", "Public role", "Public description", "Public instruction fixture")
        val memory = AiMemory("memory", role.id, "Public memory fixture")
        panel.renderContext(AiContextState(workspace = AiWorkspaceContext(role, listOf(memory))))
        descendants(panel).filterIsInstance<MaterialButton>().first {
            it.text.toString() == panel.context.getString(UiR.string.ai_context_title)
        }.performClick()
        descendants(panel).filterIsInstance<MaterialButton>().first {
            it.text.toString() == panel.context.getString(UiR.string.ai_context_preview)
        }.performClick()
        val texts = descendants(panel).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(texts.any { it.contains(role.instructions) && it.contains(role.description) })
        assertTrue(texts.contains(memory.text))
        assertFalse(texts.contains(panel.context.getString(UiR.string.ai_context_empty)))
    }

    private fun panel(fontScale: Float = 1f, night: Boolean = false): AiAssistantPanelView {
        val application = RuntimeEnvironment.getApplication()
        val config = Configuration(application.resources.configuration).apply {
            this.fontScale = fontScale
            uiMode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        return AiAssistantPanelView(ContextThemeWrapper(application.createConfigurationContext(config), R.style.Theme_ZeroInput))
    }

    @Test fun openingTypingAndReadinessChangesNeverSubmitUntilExplicitSend() {
        val panel = panel()
        val requests = mutableListOf<String>()
        panel.onSubmit = { _, text, _ -> requests += text }
        val prompt = panel.findViewById<EditText>(UiR.id.ai_assistant_prompt)
        val send = panel.findViewById<MaterialButton>(UiR.id.ai_assistant_send)
        prompt.setText("public question")
        assertFalse(send.isEnabled)
        panel.ready("Ready", true, true)
        assertTrue(requests.isEmpty())
        send.performClick()
        assertEquals(listOf("public question"), requests)
        assertFalse(prompt.isSaveEnabled)
        assertTrue(prompt.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
    }

    @Test fun streamCanBeStoppedAndLateContentIsClearedByTheOwner() {
        val panel = panel()
        var stops = 0
        panel.onCancel = { stops++ }
        panel.ready("Ready", true, true)
        panel.render(AiStreamEvent.Started)
        panel.render(AiStreamEvent.Delta("partial answer", "private reasoning"))
        assertTrue(panel.findViewById<MaterialButton>(UiR.id.ai_assistant_send).isEnabled)
        panel.findViewById<MaterialButton>(UiR.id.ai_assistant_stop).performClick()
        assertEquals(1, stops)
        panel.render(AiStreamEvent.Cancelled)
        assertEquals("", panel.findViewById<TextView>(UiR.id.ai_assistant_result).text.toString())
        assertFalse(panel.findViewById<MaterialButton>(UiR.id.ai_assistant_stop).isEnabled)
    }

    @Test fun largeAnswersRemainSelectableAndScrollableAtSmallSizesAndLargeFonts() {
        for (night in listOf(false, true)) {
            val panel = panel(2f, night)
            val answer = (1..40).joinToString("\n\n") { "Public answer section $it" }
            panel.render(AiStreamEvent.Completed(answer))
            panel.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            panel.layout(0, 0, 320, 480)
            assertTrue(panel.findViewById<View>(UiR.id.ai_assistant_body).canScrollVertically(1))
            val send = panel.findViewById<View>(UiR.id.ai_assistant_send)
            val rect = android.graphics.Rect()
            assertTrue(send.getGlobalVisibleRect(rect))
            assertTrue(rect.bottom <= 480)
            val result = panel.findViewById<TextView>(UiR.id.ai_assistant_result)
            assertTrue(result.isTextSelectable)
            assertEquals(answer, result.text.toString())
            assertTrue(panel.findViewById<MaterialButton>(UiR.id.ai_assistant_send).measuredWidth > 0)
            panel.clear()
            assertEquals("", result.text.toString())
        }
    }
}
