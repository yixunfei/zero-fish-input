package dev.zeroinput.ime

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import dev.zeroinput.ai.api.AiContextState
import dev.zeroinput.ai.api.AiMessage
import dev.zeroinput.ai.api.AiRole
import dev.zeroinput.ai.api.AiStreamEvent
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.ui.AiAssistantPanelView
import dev.zeroinput.ime.ui.AiContextCommand
import dev.zeroinput.ime.ui.AiWorkbenchPanelView
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AiWorkbenchPanelTest {
    @Test fun longTaskAnswerWrapsAndScrollsWithoutBecomingAChatResult() = withEditingPanel { panel ->
        panel.setAiDeviceAgentMode(true)
        val body = "x".repeat(dev.zeroinput.ai.api.DeviceAgentLimits.MAX_MESSAGE_CHARS)
        panel.renderAiDeviceResult(body)
        for ((width, height) in listOf(360 to 640, 640 to 320)) {
            measure(panel, width, height)
            val answer = visible(panel).filterIsInstance<TextView>().single { it.text == body }
            val scroll = answer.parent as android.widget.ScrollView
            assertTrue(scroll.height > 0 && scroll.canScrollVertically(1))
            scroll.scrollTo(0, answer.height)
            assertTrue(scroll.scrollY + scroll.height >= answer.height)
            scroll.scrollTo(0, 0)
            assertFalse(panel.isAiEditing)
            assertFalse(visible(panel).any { it.id == UiR.id.ai_insert_result })
        }
        panel.setAiDeviceAgentMode(false)
        assertFalse(panel.descendants.filterIsInstance<TextView>().any { it.text == body })
    }

    @Test fun importedAttachmentsAreVisibleAndRemovableAcrossPanelModes() = withEditingPanel { panel ->
        val name = "fixture.txt"
        val label = panel.context.getString(UiR.string.ai_remove_attachment, name)
        fun removals() = visible(panel).filterIsInstance<TextView>().filter { it.text.toString() == label }
        val removed = mutableListOf<Int>()
        panel.onAiRemoveAttachment = { index ->
            removed += index
            panel.renderAiImportedContent(false, emptyList())
        }
        assertTrue(removals().isEmpty())
        panel.renderAiImportedContent(false, listOf(name))
        measure(panel, 390, 700)
        assertTrue(removals().single().height > 0)
        panel.setAiDeviceAgentMode(true)
        assertTrue(removals().isEmpty())
        panel.setAiDeviceAgentMode(false)
        removals().single().performClick()
        assertEquals(listOf(0), removed)
        assertTrue(removals().isEmpty())
        panel.renderAiImportedContent(false, listOf(name))
        assertEquals(1, removals().size)
        panel.clearAiSession()
        visible(panel).first { it.contentDescription == panel.context.getString(UiR.string.ai_open) }.performClick()
        assertTrue(panel.isAiOpen)
        assertTrue(removals().isEmpty())
    }

    @Test fun heldBackspaceCannotFollowTheTitleBackIntoTheQuestion() = withEditingPanel { panel ->
        val router = HardwareKeyRouter(panel::dispatchKeyboardAction)
        panel.onCancelHardwareKeys = router::cancel
        var draft = "question"
        val editor = dev.zeroinput.ime.ai.AiConversationNameEditor(
            draftText = { draft }, replaceDraft = { draft = it; true },
            renameConversation = { _, _ -> fail() }, render = panel::renderAiRenaming, rejected = { fail() },
        )
        panel.onAiDraftChanged = {
            assertEquals(KeyboardAction.Backspace, it)
            draft = draft.dropLast(1)
        }
        editor.start(dev.zeroinput.ai.api.AiConversationSummary("one", "title", 1))
        val down = SystemClock.uptimeMillis()
        val held = KeyEvent(down, down, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0)
        assertTrue(router.down(held, true, true, false))
        panel.renderAiRenaming(true)
        assertTrue(router.down(KeyEvent.changeTimeRepeat(held, down + 100, 1), true, true, false))
        assertEquals("tit", draft)
        editor.cancel()
        assertTrue(router.down(KeyEvent.changeTimeRepeat(held, down + 200, 2), true, true, false))
        assertEquals(HardwareKeyRouter.Release.CONSUME, router.up(KeyEvent.changeAction(held, KeyEvent.ACTION_UP)))
        assertEquals("question", draft)
        assertTrue(router.down(KeyEvent(down + 300, down + 300, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0),
            true, true, false))
        assertEquals("questio", draft)
    }

    @Test fun pressedLetterCannotFollowARenameOrANewConversation() = withEditingPanel { panel ->
        val actions = mutableListOf<KeyboardAction>()
        panel.onAiDraftChanged = { actions += it }
        val letter = visible(panel).first { it.contentDescription?.toString() == "a" }
        fun pressWhile(change: () -> Unit) {
            val start = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                    letter.width / 2f, letter.height / 2f, 0)
                try { assertTrue(letter.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN)
            change()
            touch(MotionEvent.ACTION_UP)
        }
        pressWhile { panel.renderAiRenaming(true) }
        assertTrue(actions.isEmpty())
        pressWhile { panel.renderAiRenaming(false) }
        assertTrue(actions.isEmpty())
        var created = false
        panel.onAiNewConversation = { created = true }
        pressWhile {
            visible(panel).filterIsInstance<TextView>().single {
                it.text == panel.context.getString(UiR.string.ai_new_conversation)
            }.performClick()
        }
        assertTrue(created)
        assertTrue(actions.isEmpty())
        pressWhile { panel.clearAiSession(keepLocalPanel = true) }
        assertTrue(actions.isEmpty())
        pressWhile { panel.renderAiRenaming(false) }
        assertEquals(listOf(KeyboardAction.Text("a")), actions)
    }

    private fun withEditingPanel(test: (ZeroInputView) -> Unit) = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext,
            R.style.Theme_ZeroInput_InputMethod)
        val panel = ZeroInputView(context)
        try {
            panel.renderSession(InputSessionState(privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE)))
            visible(panel).first { it.contentDescription == context.getString(UiR.string.ai_open) }.performClick()
            assertTrue(panel.isAiEditing)
            measure(panel, 390, 700)
            test(panel)
        } finally { panel.release() }
    }

    @Test fun rejectedLocalHistoryEditsKeepTheReviewedSelectionInBothPanels() = onMain {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val state = AiContextState(
            revision = 7, localMode = true, selectedHistory = setOf(0),
            messages = listOf(AiMessage(AiRole.USER, "First"), AiMessage(AiRole.ASSISTANT, "Second")),
        )
        val actions = mutableListOf<AiContextCommand>()
        val assistant = AiAssistantPanelView(ContextThemeWrapper(target, R.style.Theme_ZeroInput)).apply {
            onContextAction = { actions += it }
            renderLocalModelMode(true)
            renderContext(state)
        }
        val keyboard = AiWorkbenchPanelView(ContextThemeWrapper(target, R.style.Theme_ZeroInput_InputMethod)).apply {
            onContextAction = { actions += it; renderContext(state) }
            renderLocalModelMode(true)
            setDeviceAgentMode(true)
            setDeviceAgentMode(false)
            renderContext(state)
        }
        fun click(panel: ViewGroup, label: String) = panel.descendants.filterIsInstance<TextView>()
            .single { it.text.toString() == label }.performClick()
        click(assistant, target.getString(UiR.string.ai_context_title))
        click(keyboard, target.getString(UiR.string.ai_context_short_count, 1))
        fun has(panel: ViewGroup, id: Int) = visible(panel).filterIsInstance<TextView>().any {
            it.text.toString() == target.getString(id)
        }
        assertFalse(has(assistant, UiR.string.ai_workspace_skills))
        assertFalse(has(assistant, UiR.string.ai_workspace_compact))
        assertFalse(has(keyboard, UiR.string.ai_page_reference))
        for (panel in listOf(assistant, keyboard)) {
            actions.clear()
            val boxes = visible(panel).filterIsInstance<CheckBox>()
            assertEquals(2, boxes.size)
            boxes.first().performClick()
            boxes.last().performClick()
            assertEquals(listOf(AiContextCommand.History(7, 0, false), AiContextCommand.History(7, 1, true)), actions)
            assertTrue(boxes.first().isChecked)
            assertFalse(boxes.last().isChecked)
            assertFalse(has(panel, UiR.string.ai_context_transient))
            assertTrue(has(panel, UiR.string.ai_local_context_hint))
            click(panel, target.getString(UiR.string.ai_local_context_preview))
            val preview = visible(panel).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(boxes.first().text.toString() in preview)
            assertFalse(boxes.last().text.toString() in preview)
            click(panel, target.getString(UiR.string.ai_context_choose))
            click(panel, target.getString(UiR.string.ai_local_context_clear))
            assertEquals(AiContextCommand.Clear(7), actions.last())
        }
        assistant.renderContext(AiContextState(localMode = true))
        assertTrue(has(assistant, UiR.string.ai_local_context_empty))
        assertFalse(has(assistant, UiR.string.ai_context_empty))
        assistant.renderLocalModelMode(false)
        assistant.renderContext(AiContextState())
        keyboard.renderLocalModelMode(false)
        keyboard.renderContext(AiContextState())
        assertTrue(has(assistant, UiR.string.ai_workspace_skills))
        assertTrue(has(assistant, UiR.string.ai_workspace_compact))
        assertTrue(has(keyboard, UiR.string.ai_page_reference))
        for (panel in listOf(assistant, keyboard)) {
            assertTrue(has(panel, UiR.string.ai_context_transient))
            assertTrue(has(panel, UiR.string.ai_context_empty))
            assertTrue(has(panel, UiR.string.ai_context_clear))
            assertFalse(has(panel, UiR.string.ai_local_context_hint))
        }
    }

    @Test fun sectionRowsAreCreatedOnDemandAndSelectionsSurviveToggling() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_ZeroInput_InputMethod)
        val panel = AiWorkbenchPanelView(context)
        val count = dev.zeroinput.ai.api.AiResultSections.MAX_SECTIONS
        val text = (1..count).joinToString("\n\n") { "Part $it" }
        fun rows() = panel.descendants.filterIsInstance<com.google.android.material.checkbox.MaterialCheckBox>()
            .filter { it.text.startsWith("Part ") }
        panel.render(AiStreamEvent.Started)
        panel.render(AiStreamEvent.Completed(text))
        assertTrue(rows().none())
        val toggle = panel.findViewById<View>(dev.zeroinput.ime.ui.R.id.ai_result_sections_toggle)
        toggle.performClick()
        assertEquals(count, rows().count())
        val first = rows().first()
        first.isChecked = true
        toggle.performClick()
        toggle.performClick()
        assertSame(first, rows().first())
        assertTrue(first.isChecked)
        panel.render(AiStreamEvent.Cancelled)
        assertTrue(rows().none())
    }

    @Test fun draftShowsUnconvertedCodeAsAnUnderlinedComposition() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_ZeroInput_InputMethod)
        val panel = AiWorkbenchPanelView(context)
        panel.renderDraft("你好", language = dev.zeroinput.engine.api.InputLanguage.CHINESE, preedit = "nihao")
        val draft = panel.findViewById<TextView>(dev.zeroinput.ime.ui.R.id.ai_draft_text)
        assertEquals("你好nihao", draft.text.toString())
        val composing = draft.text as android.text.Spanned
        val spans = composing.getSpans(2, composing.length, android.text.style.UnderlineSpan::class.java)
        assertEquals("Unconverted code must not look like committed draft text", 1, spans.size)
        assertEquals(2, composing.getSpanStart(spans.single()))
        panel.renderDraft("你好世界", language = dev.zeroinput.engine.api.InputLanguage.CHINESE)
        assertEquals("你好世界", draft.text.toString())
    }

    @Test fun resetClosesFullPreviewBeforeReusingThePanel() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_ZeroInput_InputMethod)
        val panel = AiWorkbenchPanelView(context)
        val reference = "public reference ".repeat(80)
        val state = dev.zeroinput.ai.api.AiContextState(references = listOf(dev.zeroinput.ai.api.AiReference(reference)))
        panel.renderContext(state)
        panel.renderPage(emptyList(), false, false)
        panel.clearPage()
        visible(panel).filterIsInstance<TextView>().single {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_context_preview)
        }.performClick()
        assertTrue(visible(panel).filterIsInstance<TextView>().any { it.text == reference })
        panel.reset()
        panel.renderContext(state)
        panel.renderPage(emptyList(), false, false)
        panel.clearPage()
        assertFalse(visible(panel).filterIsInstance<TextView>().any { it.text == reference })
        assertTrue(visible(panel).filterIsInstance<TextView>().any {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_context_preview)
        })
    }

    @Test fun confirmedReferencesUseShortRowsUntilExplicitPreviewAndResetOnPaneExit() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_ZeroInput_InputMethod)
        val panel = AiWorkbenchPanelView(context)
        val reference = "public reference ".repeat(80)
        panel.renderContext(dev.zeroinput.ai.api.AiContextState(references = listOf(dev.zeroinput.ai.api.AiReference(reference))))
        panel.renderPage(emptyList(), false, false)
        panel.clearPage()
        assertFalse(visible(panel).filterIsInstance<TextView>().any { it.text == reference })
        visible(panel).filterIsInstance<TextView>().single {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_context_preview)
        }.performClick()
        assertTrue(visible(panel).filterIsInstance<TextView>().any { it.text == reference })
        panel.render(AiStreamEvent.Started)
        panel.renderPage(emptyList(), false, false)
        panel.clearPage()
        assertFalse(visible(panel).filterIsInstance<TextView>().any { it.text == reference })
    }

    @Test fun streamFailureWhileBrowsingConversationsBecomesVisibleAndDisablesInsertion() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_ZeroInput_InputMethod)
        val panel = AiWorkbenchPanelView(context)
        panel.renderDraft("public question")
        panel.render(AiStreamEvent.Started)
        panel.render(AiStreamEvent.Delta("public partial response"))
        visible(panel).filterIsInstance<TextView>().single {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_conversations_title)
        }.performClick()
        assertFalse(visible(panel).any { it.id == dev.zeroinput.ime.ui.R.id.ai_result_text })
        panel.render(AiStreamEvent.Failed(dev.zeroinput.ai.api.AiProviderError.Response("public fixture failure")))
        val result = visible(panel).filterIsInstance<TextView>().single { it.id == dev.zeroinput.ime.ui.R.id.ai_result_text }
        assertEquals(context.getString(dev.zeroinput.ime.ui.R.string.ai_response_invalid), result.text.toString())
        assertFalse(visible(panel).filterIsInstance<TextView>().single {
            it.id == dev.zeroinput.ime.ui.R.id.ai_insert_result
        }.isEnabled)
    }

    @Test fun pageChecklistKeepsOnlyBoundedUnicodePreviewAndPreservesSelectionIndices() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_ZeroInput_InputMethod)
        val panel = ZeroInputView(context)
        panel.renderSession(InputSessionState(privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE)))
        visible(panel).first { it.contentDescription == context.getString(dev.zeroinput.ime.ui.R.string.ai_open) }.performClick()
        val prefix = "x".repeat(159)
        val source = prefix + "\uD83D\uDE00" + "public excluded tail".repeat(100)
        var selected = emptyList<Int>()
        panel.onAiPageSelected = { selected = it }
        panel.renderAiPage(listOf(source, "public second reference"))
        val choices = visible(panel).filterIsInstance<com.google.android.material.checkbox.MaterialCheckBox>()
        assertEquals(2, choices.size)
        assertTrue(choices.none { it.isChecked })
        val preview = choices.first().text.toString()
        assertTrue(preview.contains(prefix))
        assertFalse(preview.contains("public excluded tail"))
        assertTrue(preview.none { it.isSurrogate() })
        choices.last().isChecked = true
        visible(panel).filterIsInstance<TextView>().single {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_page_add)
        }.performClick()
        assertEquals(listOf(1), selected)
        panel.clearAiPage()
        assertTrue(visible(panel).filterIsInstance<com.google.android.material.checkbox.MaterialCheckBox>().isEmpty())
        panel.release()
    }

    @Test fun newChatIsAvailableDuringEditingAndGenerationAndDoesNotSend() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_ZeroInput_InputMethod)
        val panel = AiWorkbenchPanelView(context)
        var chats = 0
        var sends = 0
        panel.onNewConversation = { chats++; panel.render(AiStreamEvent.Cancelled); panel.renderDraft("") }
        panel.onSubmit = { _, _, _ -> sends++ }
        for (generating in listOf(false, true)) {
            panel.setEditing(true)
            panel.renderDraft("public draft")
            if (generating) panel.render(AiStreamEvent.Started)
            val newChat = visible(panel).filterIsInstance<TextView>().single {
                it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_new_conversation) }
            assertTrue(newChat.isEnabled)
            newChat.performClick()
            assertTrue(panel.editing)
        }
        assertEquals(2, chats)
        assertEquals(0, sends)
    }

    @Test fun selectingTranslateRequiresExplicitSendAndConversationDoesNotEraseResult() = onMain {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val context = ContextThemeWrapper(target, R.style.Theme_ZeroInput_InputMethod)
        val panel = AiWorkbenchPanelView(context)
        var requests = 0
        var inserted = ""
        panel.onSubmit = { _, _, _ -> requests++ }
        panel.onInsert = { value, _, _ -> inserted = value }
        panel.renderDraft("public fixture")
        panel.setEditing(false)
        visible(panel).filterIsInstance<TextView>().first {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_action_translate)
        }.performClick()
        assertEquals(0, requests)
        panel.render(AiStreamEvent.Started)
        panel.renderConversation(dev.zeroinput.ai.api.AiConversation(title = "public fixture"))
        panel.render(AiStreamEvent.Completed("public response"))
        panel.findViewById<View>(dev.zeroinput.ime.ui.R.id.ai_result_sections_toggle).performClick()
        val insertButton = visible(panel).filterIsInstance<TextView>().first {
            it.id == dev.zeroinput.ime.ui.R.id.ai_insert_result
        }
        assertFalse(insertButton.isEnabled)
        insertButton.performClick()
        assertEquals("No response section is selected yet", "", inserted)
        visible(panel).filterIsInstance<com.google.android.material.checkbox.MaterialCheckBox>().first {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_select_all)
        }.performClick()
        visible(panel).filterIsInstance<TextView>().first {
            it.id == dev.zeroinput.ime.ui.R.id.ai_insert_result
        }.performClick()
        assertEquals("public response", inserted)
    }

    @Test fun draftAndResultsRemainInsidePanelAcrossThemesAndRotation() {
        for (night in listOf(false, true)) for (landscape in listOf(false, true)) for (scale in listOf(1f, 1.3f)) {
            onMain { checkWorkbenchLayout(night, landscape, scale) }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
    }

    private fun checkWorkbenchLayout(night: Boolean, landscape: Boolean, scale: Float) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(target.resources.configuration).apply {
            fontScale = scale
            orientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            screenWidthDp = if (landscape) 640 else 320
            screenHeightDp = if (landscape) 320 else 640
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        val context = ContextThemeWrapper(target.createConfigurationContext(configuration), R.style.Theme_ZeroInput_InputMethod)
        val panel = ZeroInputView(context)
        panel.renderSession(InputSessionState(privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE)))
        visible(panel).first { it.contentDescription == context.getString(dev.zeroinput.ime.ui.R.string.ai_open) }.performClick()
        assertTrue(panel.isAiOpen)
        assertTrue(panel.isAiEditing)
        val workbench = visible(panel).filterIsInstance<AiWorkbenchPanelView>().single()
        var inserts = 0
        panel.onAiInsert = { _, _, _ -> inserts++ }
        panel.renderAiDraftCaret(dev.zeroinput.ime.ui.DraftCaretUi(7, 1))
        panel.renderAiDraft("public fixture", InputSessionState())
        panel.renderAiModels(listOf("public-long-model-name", "public-other"), "public-long-model-name")
        captureAndCheck(panel, configuration, night, "draft")
        panel.renderAiPage(listOf("public first reference", "public unchecked reference"), false)
        captureAndCheck(panel, configuration, night, "page")
        panel.renderAiContext(dev.zeroinput.ai.api.AiContextState(references =
            listOf(dev.zeroinput.ai.api.AiReference("public selected reference"))))
        panel.clearAiPage()
        captureAndCheck(panel, configuration, night, "context")
        visible(workbench).filterIsInstance<TextView>().first {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_show_result)
        }.performClick()
        panel.renderAi(AiStreamEvent.Started)
        panel.renderAi(AiStreamEvent.Completed("public response"))
        assertEquals(0, inserts)
        measure(panel, configuration.screenWidthDp, configuration.screenHeightDp)
        captureAndCheck(panel, configuration, night, "result")
        workbench.findViewById<View>(dev.zeroinput.ime.ui.R.id.ai_result_sections_toggle).performClick()
        measure(panel, configuration.screenWidthDp, configuration.screenHeightDp)
        val response = visible(workbench).filterIsInstance<com.google.android.material.checkbox.MaterialCheckBox>().single {
            it.text == "public response"
        }
        val viewport = response.parent.parent.parent.parent as android.widget.ScrollView
        assertTrue("Answer must have a readable viewport", viewport.height >= 48 * context.resources.displayMetrics.density)
        assertTrue(workbench.height > 0)
        assertTrue(panel.measuredHeight <= (configuration.screenHeightDp * context.resources.displayMetrics.density).toInt())
        val insertButton = visible(workbench).filterIsInstance<TextView>().first {
            it.id == dev.zeroinput.ime.ui.R.id.ai_insert_result
        }
        assertFalse(insertButton.isEnabled)
        insertButton.performClick()
        assertEquals("Insertion requires explicit section selection", 0, inserts)
        visible(workbench).filterIsInstance<com.google.android.material.checkbox.MaterialCheckBox>().first {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_select_all)
        }.performClick()
        visible(workbench).filterIsInstance<TextView>().first {
            it.id == dev.zeroinput.ime.ui.R.id.ai_insert_result
        }.performClick()
        assertEquals(1, inserts)
        panel.renderSession(InputSessionState(privacy = SessionPrivacy(false, true, false, PrivacyReason.INCOGNITO_MODE)))
        assertFalse(panel.isAiOpen)
        assertFalse(visible(panel).any { it is AiWorkbenchPanelView })
        panel.release()
    }

    @Test fun pageChecklistAndContextSelectionRequireExplicitActions() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_ZeroInput_InputMethod)
        val panel = AiWorkbenchPanelView(context)
        var selected = emptyList<Int>()
        var sends = 0
        panel.onPageSelected = { selected = it }
        panel.onSubmit = { _, _, _ -> sends++ }
        panel.renderDraft("question")
        panel.renderPage(listOf("public first", "public second"), false, false)
        val checks = visible(panel).filterIsInstance<com.google.android.material.checkbox.MaterialCheckBox>()
        assertEquals(2, checks.size)
        assertTrue(checks.none { it.isChecked })
        checks[1].isChecked = true
        visible(panel).filterIsInstance<TextView>().single {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_page_add)
        }.performClick()
        assertEquals(listOf(1), selected)
        assertEquals(0, sends)
        panel.clearPage()
        assertFalse(visible(panel).filterIsInstance<TextView>().any { it.text == "public first" })
        panel.renderContext(dev.zeroinput.ai.api.AiContextState(4,
            listOf(dev.zeroinput.ai.api.AiMessage(dev.zeroinput.ai.api.AiRole.USER, "public history"))))
        var intent: dev.zeroinput.ime.ui.AiContextCommand? = null
        panel.onContextAction = { intent = it }
        visible(panel).filterIsInstance<com.google.android.material.checkbox.MaterialCheckBox>().single().isChecked = true
        assertEquals(dev.zeroinput.ime.ui.AiContextCommand.History(4, 0, true), intent)
        assertEquals(0, sends)
        panel.reset()
        assertFalse(visible(panel).filterIsInstance<TextView>().any { it.text == "public history" })
    }

    @Test fun conversationListIsSeparateAndRenameUsesExplicitSave() = onMain {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_ZeroInput_InputMethod)
        val panel = AiWorkbenchPanelView(context)
        var rename = ""
        panel.onConversationRename = { rename = it.id }
        panel.renderHistoryStatus(true, false, false)
        panel.renderConversations(listOf(dev.zeroinput.ai.api.AiConversationSummary("one", "public title", 0)))
        assertFalse(visible(panel).filterIsInstance<TextView>().any { it.text == "public title" })
        visible(panel).filterIsInstance<TextView>().single {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_conversations_title)
        }.performClick()
        assertTrue(visible(panel).filterIsInstance<TextView>().any { it.text == "public title" })
        visible(panel).filterIsInstance<TextView>().single {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_conversation_rename)
        }.performClick()
        assertEquals("one", rename)
        panel.renderRenaming(true)
        assertTrue(panel.editing)
        assertTrue(visible(panel).filterIsInstance<TextView>().any {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_rename_save) })
        panel.renderRenaming(false)
        assertTrue(visible(panel).filterIsInstance<TextView>().any {
            it.text == context.getString(dev.zeroinput.ime.ui.R.string.ai_submit) })
    }

    private fun captureAndCheck(panel: ZeroInputView, configuration: Configuration, night: Boolean, stage: String) {
        measure(panel, configuration.screenWidthDp, configuration.screenHeightDp)
        val workbench = visible(panel).filterIsInstance<AiWorkbenchPanelView>().single()
        val selectedAction = visible(workbench).filterIsInstance<MaterialButton>().single { it.isChecked }
        val container = checkNotNull(selectedAction.backgroundTintList)
            .getColorForState(selectedAction.drawableState, 0)
        assertTrue("Selected action text must remain readable", ColorUtils.calculateContrast(
            selectedAction.currentTextColor, container) >= 4.5)
        val labels = if (stage == "page") listOf(dev.zeroinput.ime.ui.R.string.ai_page_add,
            dev.zeroinput.ime.ui.R.string.ai_page_cancel, dev.zeroinput.ime.ui.R.string.ai_new_conversation)
        else listOf(dev.zeroinput.ime.ui.R.string.ai_submit, dev.zeroinput.ime.ui.R.string.ai_insert_all,
            dev.zeroinput.ime.ui.R.string.ai_new_conversation,
            if (panel.isAiEditing) dev.zeroinput.ime.ui.R.string.ai_read else dev.zeroinput.ime.ui.R.string.ai_edit)
        val headerLabels = if (stage == "draft" || stage == "result")
            listOf(dev.zeroinput.ime.ui.R.string.ai_show_thinking_short) else emptyList()
        for (label in labels + headerLabels) {
            val button = visible(workbench).filterIsInstance<TextView>().first { it.text == it.context.getString(label) }
            val rect = Rect().also { button.getDrawingRect(it); workbench.offsetDescendantRectToMyCoords(button, it) }
            assertTrue("$stage command '${button.text}' is outside workbench at ${configuration.screenWidthDp}x${configuration.screenHeightDp} scale ${configuration.fontScale}: $rect / ${workbench.width}x${workbench.height}",
                rect.top >= 0 && rect.bottom <= workbench.height && rect.left >= 0 && rect.right <= workbench.width)
            assertTrue("Command must remain a full touch target", button.height >= 48 * button.resources.displayMetrics.density)
            val layout = checkNotNull(button.layout)
            assertTrue("Command text must fit: ${button.text} at ${configuration.screenWidthDp}dp / ${configuration.fontScale}", (0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
            assertEquals(button.text.length, layout.getLineEnd(layout.lineCount - 1))
            assertTrue("Command text must fit horizontally: ${button.text}",
                (0 until layout.lineCount).all {
                    layout.getLineMax(it) <= button.width - button.compoundPaddingLeft - button.compoundPaddingRight + 1
                })
            if (button.id == dev.zeroinput.ime.ui.R.id.ai_thinking_toggle) {
                assertEquals(1, layout.lineCount)
                val toggle = button as androidx.appcompat.widget.SwitchCompat
                assertNotNull("Thinking toggle must render its thumb", toggle.thumbDrawable)
                assertNotNull("Thinking toggle must render its track", toggle.trackDrawable)
            }
            assertTrue("Command text must fit vertically: ${button.text}",
                layout.height <= button.height - button.compoundPaddingTop - button.compoundPaddingBottom)
        }
        visible(panel).forEach { it.viewTreeObserver.dispatchOnPreDraw() }
        val image = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
        try {
            panel.draw(Canvas(image))
            val more = visible(workbench).single {
                it.contentDescription == it.context.getString(dev.zeroinput.ime.ui.R.string.ai_more)
            }
            val rect = Rect().also { more.getDrawingRect(it); panel.offsetDescendantRectToMyCoords(more, it) }
            val radius = (12 * more.resources.displayMetrics.density).toInt()
            val pixels = IntArray(radius * radius * 4)
            image.getPixels(pixels, 0, radius * 2, rect.centerX() - radius, rect.centerY() - radius, radius * 2, radius * 2)
            assertTrue("More command must render a visible icon", pixels.distinct().size > 1)
            val folder = java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
                "ai-interaction-fixtures").apply { mkdirs() }
            java.io.File(folder, "ai-$stage-${configuration.screenWidthDp}-${configuration.fontScale}-${if (night) "dark" else "light"}.png")
                .outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { image.recycle() }
    }

    private fun measure(view: View, width: Int, height: Int) {
        val density = view.resources.displayMetrics.density
        view.measure(View.MeasureSpec.makeMeasureSpec((width * density).toInt(), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((height * density).toInt(), View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }
    private fun visible(view: View): List<View> = if (view.visibility != View.VISIBLE) emptyList() else
        listOf(view) + if (view is ViewGroup) (0 until view.childCount).flatMap { visible(view.getChildAt(it)) } else emptyList()
    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
