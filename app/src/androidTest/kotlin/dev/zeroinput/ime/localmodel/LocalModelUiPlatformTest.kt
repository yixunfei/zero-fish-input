package dev.zeroinput.ime.localmodel

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Point
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ai.api.AiConversation
import dev.zeroinput.ai.api.AiLimits
import dev.zeroinput.ai.api.AiMessage
import dev.zeroinput.ai.api.AiReference
import dev.zeroinput.ai.api.AiRole
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ai.AiAssistantActivity
import dev.zeroinput.ime.ai.AiAssistantLauncherActivity
import dev.zeroinput.ime.testing.DeviceTouch
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.userdata.AiConfiguration
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class LocalModelUiPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val graph get() = (context.applicationContext as ZeroInputApplication).graph

    @Test fun compareTypingOnCleanEmulator() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalTyping") == "true")
        check(shell("getprop ro.kernel.qemu").trim() == "1")
        withPublicModel { entry -> InstalledTextProbe().compareTyping(entry, emulatorFixture = true) }
    }

    // Only for a disposable emulator after a real settings installation. The handset probe
    // requires the tester's switches to be set already and never changes configuration.
    @Test fun measureDownloadedTextModelOnCleanEmulator() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("publicInstalledModelBenchmark") == "true")
        check(shell("getprop ro.kernel.qemu").trim() == "1")
        check(args.getString("useDownloadedPublicModel") == "true")
        withPublicModel(allowDownloaded = true) { entry ->
            InstalledTextProbe().measure(entry, repeatPolish = true)
        }
    }

    @Test fun offlineAssistantOffersLocalModelWithNoRemoteSetup() = withPublicModel(allowDownloaded = true) { entry ->
        val assistant = launchAssistant()
        try {
            selectLocalModel(entry.name)
            val answer = runAssistantPrompt(assistant, entry.name, "question", "What is the capital of France?")
            assertTrue("The offline question must reach the reviewed model", answer.contains("Paris", ignoreCase = true))

            click(UiR.string.ai_new_conversation)
            click(UiR.string.ai_action_ask)
            click(UiR.string.ai_action_polish)
            val polished = runAssistantPrompt(assistant, entry.name, "polish", "we meet friday at 9 a.m. at riverside library.")
            val keptDay = Regex("\\b(?:Friday|Fri)\\b", RegexOption.IGNORE_CASE).containsMatchIn(polished)
            val keptTime = Regex("\\b(?:(?:9|nine)(?::00)?\\s*a\\.?\\s*m\\b|09:00\\b|" +
                "(?:9|nine)\\s+(?:o['’]clock\\s+)?in the morning\\b)", RegexOption.IGNORE_CASE).containsMatchIn(polished)
            val keptPlace = polished.contains("Riverside Library", ignoreCase = true)
            assertTrue("Polish facts: day=$keptDay, time=$keptTime, place=$keptPlace, empty=${polished.isBlank()}",
                keptDay && keptTime && keptPlace)
            onMain { assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt).setText("Public draft to clear") }
            val switchLabel = assistant.getString(UiR.string.ai_switch_named_model, entry.name)
            clickView("selected on-device model") { it.contentDescription == switchLabel }
            click(UiR.string.ai_remote_mode)
            click(R.string.ai_chat_confirm_switch)
            await(15_000) {
                assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt).text.isEmpty() &&
                    assistant.findViewById<TextView>(UiR.id.ai_assistant_result).text.isEmpty()
            }
        } finally { onMain { assistant.finish() } }
    }

    @Test fun stoppingAnActiveLocalAnswerAllowsAnImmediateFollowUp() = withPublicModel(allowDownloaded = true) { entry ->
        val model = checkNotNull(graph.localModels.store.acquire(entry.release.id) { false }).use {
            it.files.last()
        }
        val assistant = launchAssistant()
        try {
            selectLocalModel(entry.name)
            val prompt = assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt)
            val send = assistant.findViewById<View>(UiR.id.ai_assistant_send)
            val stop = assistant.findViewById<View>(UiR.id.ai_assistant_stop)
            val result = assistant.findViewById<TextView>(UiR.id.ai_assistant_result)
            await(15_000) { send.isEnabled && assistant.hasWindowFocus() }
            onMain {
                prompt.setText("Write a numbered list of 100 common animals, with one sentence about each.")
                assertTrue(send.isEnabled && send.performClick())
                assertTrue(showsStatus(UiR.string.ai_local_preparing))
            }
            awaitMappedModel(model, timeoutMillis = 85_000)
            await(30_000) { showsStatus(UiR.string.ai_generating) }
            onMain {
                assertTrue(stop.isEnabled && stop.performClick())
                assertTrue(result.text.isEmpty() && !stop.isEnabled)
                prompt.setText("What is the capital of France?")
                assertTrue(send.isEnabled && send.performClick())
                assertTrue("The follow-up request must actually start", stop.isEnabled)
            }
            await(RESPONSE_TIMEOUT_MILLIS) { !stop.isEnabled }
            onMain { assertTrue("The follow-up request must return the expected answer", result.text.contains("Paris", ignoreCase = true)) }
        } finally { onMain { assistant.finish() } }
    }

    @Test fun offlineAssistantRewritesTheChineseDraftAndKeepsItsFacts() = withPublicModel(allowDownloaded = true) { entry ->
        val assistant = launchAssistant()
        try {
            selectLocalModel(entry.name)
            click(UiR.string.ai_action_ask)
            click(UiR.string.ai_action_rewrite)
            val draft = "周四14:20。河畔图书馆。带3支蓝笔，填报名表。"
            val edited = runAssistantPrompt(assistant, entry.name, "rewrite_zh", draft)
            assertTrue("Rewrite must return a changed draft", edited.isNotBlank() && edited.trim() != draft)
            assertTrue("Rewrite must keep the weekday", Regex("星期四|周四|禮拜四|礼拜四").containsMatchIn(edited))
            val time = Regex("14[:：]20|14[点點]20|下午[两兩二2][点點](?:二十|20)")
            assertTrue("Rewrite must keep the time", time.containsMatchIn(edited))
            assertTrue("Rewrite must keep the place", Regex("河畔[图圖][书書][馆館]").containsMatchIn(edited))
            assertTrue("Rewrite must keep the number and color", Regex("[三3]\\s*[支枝]\\s*[蓝藍].{0,4}[笔筆]").containsMatchIn(edited))
            assertTrue("Rewrite must keep the purpose", Regex("[报報]名表").containsMatchIn(edited))
        } finally { onMain { assistant.finish() } }
    }

    @Test fun qwen17PolishPreservesTheAfternoonClockWithoutInventingAMorning() = withQwen17 { entry ->
        val assistant = launchAssistant()
        try {
            selectLocalModel(entry.name)
            click(UiR.string.ai_action_ask)
            click(UiR.string.ai_action_polish)
            val draft = "请大家周四14:20来河畔图书馆，记得带3支蓝笔和报名表，别忘了带。"
            val edited = runAssistantPrompt(assistant, entry.name, "polish_clock", draft)
            assertTrue("Keep the original clock", "14:20" in edited && "上午" !in edited && "早上" !in edited)
            assertTrue("Retain the appointment", "周四" in edited && "河畔图书馆" in edited)
            assertTrue("Keep the requested supplies", "3支蓝笔" in edited && "报名表" in edited)
            assertTrue("Actually polish the draft", edited != draft)
        } finally { onMain { assistant.finish() } }
    }

    @Test fun qwen17KeyboardPolishKeepsBothTimesInAQuestion() = withQwen17 { entry ->
        withOfflineKeyboard(entry) { editor ->
            click(UiR.string.ai_action_polish)
            val draft = "明天的课是13:00开始，还是13:30开始？我想问下。"
            val edited = runKeyboardPrompt(entry.name, "polish_time_choice", draft)
            assertTrue("Keep both choices in order", "13:00" in edited && edited.indexOf("13:00") < edited.indexOf("13:30"))
            assertTrue("Keep the question", "明天" in edited && "课" in edited && '？' in edited && "上午" !in edited)
            insertKeyboardPreview(editor, edited)
        }
    }

    @Test fun qwen17PolishKeepsTheOriginalAndRevisedAppointments() = withQwen17 { entry ->
        withOfflineKeyboard(entry) { editor ->
            click(UiR.string.ai_action_polish)
            val draft = "活动从周五17:00改到周六14:00了，麻烦大家注意下时间。"
            val edited = runKeyboardPrompt(entry.name, "polish_reschedule", draft)
            assertTrue("Keep the original appointment", "周五" in edited && "17:00" in edited)
            assertTrue("Keep the revised appointment", "周六" in edited && "14:00" in edited)
            assertTrue("Keep the direction of the change",
                Regex("周五\\s*17:00.*(改|调|变更).*周六\\s*14:00").containsMatchIn(edited))
            insertKeyboardPreview(editor, edited)
        }
    }

    @Test fun smallQwenAssistantReturnsOnlyTheRevisedTime() = withSmallQwen { entry ->
        val assistant = launchAssistant()
        try {
            selectLocalModel(entry.name)
            val draft = "班次从18:20调整到19:45。只输出变更后的时间，格式HH:MM。"
            val answer = runAssistantPrompt(assistant, entry.name, "ask_time_only", draft)
            assertTrue("Expected just the new time", answer == "19:45")
        } finally { onMain { assistant.finish() } }
    }

    @Test fun smallQwenKeyboardPreviewsOnlyTheRequestedIdentifier() = withSmallQwen { entry ->
        withOfflineKeyboard(entry) { editor ->
            val draft = "退货单号：RT-0138。请只返回单号。"
            val answer = runKeyboardPrompt(entry.name, "ask_id_only", draft)
            assertTrue("Expected just the identifier", answer == "RT-0138")
            insertKeyboardPreview(editor, answer)
        }
    }

    @Test fun smallQwenPolishKeepsTheDirectionOfAChangeAndTheQuestion() = withSmallQwen { entry ->
        val assistant = launchAssistant()
        try {
            selectLocalModel(entry.name)
            click(UiR.string.ai_action_ask)
            click(UiR.string.ai_action_polish)
            val draft = "能帮我确认一下吗，7月9日改成7月19日了，对吗？"
            val polished = runAssistantPrompt(assistant, entry.name, "polish_date_change", draft)
            val oldDate = polished.indexOf("7月9日")
            val newDate = polished.indexOf("7月19日")
            assertTrue("Keep both dates in their original order", oldDate >= 0 && newDate > oldDate)
            val relation = polished.substring(oldDate + "7月9日".length, newDate).trim()
            val change = Regex("(?:已|已经)?(?:调整|变更|更改|改|推迟|延后)(?:为|到|成|至)").matches(relation)
            val question = '？' in polished
            val revised = polished.trim() != draft
            assertTrue("Date edit: change=$change, question=$question, revised=$revised, " +
                "adjustment=${"调整" in relation}, postponement=${"推迟" in relation}, range=${relation == "至" || relation == "到"}",
                change && question && revised)
        } finally { onMain { assistant.finish() } }
    }

    @Test fun smallQwenKeyboardRewriteKeepsBothQuantitiesAndTheQuestion() = withSmallQwen { entry ->
        withOfflineKeyboard(entry) { editor ->
            click(UiR.string.ai_action_rewrite)
            val draft = "面包每袋8.50元。要4袋。小齐可以先垫付吗？"
            val edited = runKeyboardPrompt(entry.name, "rewrite_amounts", draft)
            assertTrue("Keep the price and number of bags", "8.50元" in edited && "4袋" in edited)
            assertTrue("Do not answer the question", "小齐" in edited && "垫付" in edited && '？' in edited)
            assertTrue("Combine fragments into a message", edited.trim() != draft)
            insertKeyboardPreview(editor, edited)
        }
    }

    @Test fun smallQwenPolishKeepsTheCompleteLinkAndTheQuestion() = withSmallQwen { entry ->
        withOfflineKeyboard(entry) { editor ->
            click(UiR.string.ai_action_polish)
            val link = "https://example.org/a-b?qty=4&lang=zh"
            val draft = "请确认链接 $link 能打开吗？"
            val edited = runKeyboardPrompt(entry.name, "polish_link", draft)
            assertTrue("Keep the entire public URL once", edited.split(link).size == 2)
            assertTrue("Keep the question", '？' in edited)
            insertKeyboardPreview(editor, edited)
        }
    }

    @Test fun smallQwenPolishesTheAnnouncementWithoutShiftingItsStartTime() = withSmallQwen { entry ->
        val assistant = launchAssistant()
        try {
            selectLocalModel(entry.name)
            click(UiR.string.ai_action_ask)
            click(UiR.string.ai_action_polish)
            val draft = "您好，原定于9月5日14:20开始的说明会，现调整至当日15:40，地点仍在东厅，敬请知悉。"
            val edited = runAssistantPrompt(assistant, entry.name, "polish_clock_change", draft)
            assertTrue("Keep both clocks in order", Regex("[0-9]+:[0-9]+").findAll(edited)
                .map { it.value }.toList() == listOf("14:20", "15:40"))
            assertTrue("Keep date and venue", "9月5日" in edited && "东厅" in edited)
        } finally { onMain { assistant.finish() } }
    }

    @Test fun smallQwenKeyboardRewritesTheMessageWithTheFullLinkOnce() = withSmallQwen { entry ->
        withOfflineKeyboard(entry) { editor ->
            click(UiR.string.ai_action_rewrite)
            val link = "https://example.org/r?x=1&y=8"
            val edited = runKeyboardPrompt(entry.name, "rewrite_link_en", "Send this link to Jay please, thanks! $link")
            assertTrue("Keep the recipient and URL once", "Jay" in edited && edited.split(link).size == 2)
            assertTrue("Use plain text", '[' !in edited && ']' !in edited)
            insertKeyboardPreview(editor, edited)
        }
    }

    @Test fun smallQwenPolishesTheEnglishQuestionWithoutChangingTheAmount() = withSmallQwen { entry ->
        val assistant = launchAssistant()
        try {
            selectLocalModel(entry.name)
            click(UiR.string.ai_action_ask)
            click(UiR.string.ai_action_polish)
            val draft = "Can you please please confirm the total is $12.50, not $21.50?"
            val edited = runAssistantPrompt(assistant, entry.name, "polish_amounts_en", draft)
            assertTrue("Keep the question", edited.endsWith('?') && edited.startsWith("Can you", ignoreCase = true))
            assertTrue("Remove the repeated word", !edited.contains("please please", ignoreCase = true))
            assertTrue("Keep the amount and the correction", edited.contains("$12.50, not $21.50"))
        } finally { onMain { assistant.finish() } }
    }

    @Test fun smallQwenKeyboardEditsTheEnglishRequestWithoutAcceptingIt() = withSmallQwen { entry ->
        withOfflineKeyboard(entry) { editor ->
            click(UiR.string.ai_action_rewrite)
            val draft = "Can you send me the 3 forms by 11:30 on Friday?"
            val edited = runKeyboardPrompt(entry.name, "rewrite_request_en", draft)
            assertTrue("Keep the request and its recipient", edited.endsWith('?') &&
                Regex("^(Can|Could|Would) you .*send me ", RegexOption.IGNORE_CASE).containsMatchIn(edited))
            assertTrue("Keep the count and deadline", "3 forms" in edited && "11:30" in edited && "Friday" in edited)
            insertKeyboardPreview(editor, edited)
        }
    }

    @Test fun offlineAssistantRewritesTheEnglishDraftAndKeepsItsFacts() = withPublicModel { entry ->
        val assistant = launchAssistant()
        try {
            selectLocalModel(entry.name)
            click(UiR.string.ai_action_ask)
            click(UiR.string.ai_action_rewrite)
            val draft = "Tuesday. 2:20 p.m. at Maple Library. Bring three blue pens and the sign-up form."
            val edited = runAssistantPrompt(assistant, entry.name, "rewrite_en", draft)
            assertEnglishMeetingRewrite(draft, edited)
        } finally { onMain { assistant.finish() } }
    }

    @Test fun assistantReopensOnTheChosenModelWithNoDraftAndNoKeyboardSelection() = withPublicModel { entry ->
        val first = launchAssistant()
        try {
            selectLocalModel(entry.name)
            await(10_000) { graph.settings.assistantModel.selection == entry.release.id }
            onMain {
                assertTrue(graph.settings.keyboardModel.selection == null)
                first.findViewById<EditText>(UiR.id.ai_assistant_prompt).setText("Unsaved public draft")
            }
        } finally { onMain { first.finish() } }
        await(10_000) { first.isDestroyed }
        val second = launchAssistant()
        try {
            await(10_000) {
                views().any { it.contentDescription == it.context.getString(UiR.string.ai_switch_named_model, entry.name) } &&
                    second.findViewById<View>(UiR.id.ai_assistant_send).isEnabled
            }
            onMain { assertTrue(second.findViewById<EditText>(UiR.id.ai_assistant_prompt).text.isEmpty()) }
            val answer = runAssistantPrompt(second, entry.name, "calculation", "一盒有6支笔，3盒一共有几支？")
            assertTrue("Expected the product in the answer", "18" in answer || "十八" in answer)
        } finally { onMain { second.finish() } }
    }

    @Test fun keyboardReopensOnModelAndContinuesWithoutReturningToHost() = withPublicModel(allowDownloaded = true) { entry ->
        withOfflineKeyboard(entry) { editor ->
            val panel = onMain {
                assertTrue(graph.settings.assistantModel.selection == null)
                keyboard().onAiDraftChanged(KeyboardAction.LiteralText("Public draft"))
                keyboard().also { it.returnToKeyboard() }
            }
            clickView("reopen keyboard AI") { it.contentDescription == it.context.getString(UiR.string.ai_open) }
            await(15_000) {
                panel.isAiEditing && panel.findViewById<View>(UiR.id.ai_model_button).let {
                    it.contentDescription == it.context.getString(UiR.string.ai_switch_named_model, entry.name)
                }
            }
            val questions = listOf("中国的首都是哪里？", "法国的首都是哪里？", "中国的首都是哪里？")
            for ((index, question) in questions.withIndex()) {
                val answer = runKeyboardPrompt(entry.name, "follow_up_$index", question)
                assertTrue("Expected a matching capital", (if (index == 1) "巴黎" else "北京") in answer)
                onMain {
                    assertTrue(editor.editor.text.isEmpty() && panel === keyboard() && panel.isAiOpen)
                    if (index != questions.lastIndex) {
                        assertTrue(panel.findViewById<TextView>(UiR.id.ai_draft_text).performClick())
                        repeat(question.length) { panel.onAiDraftChanged(KeyboardAction.Backspace) }
                    }
                }
            }
            // A change to the editor must revoke the preview without dismissing the local workspace.
            onMain {
                val service = keyboardService(panel)
                val subtype = checkNotNull(editor.getSystemService(InputMethodManager::class.java).currentInputMethodSubtype)
                service.onCreateInputMethodInterface().changeInputMethodSubtype(subtype)
                assertTrue("A repeated subtype must retain the preview", panel.isAiOpen &&
                    panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled)
                // Mutate the existing Editable to avoid setText restarting the entire input binding.
                editor.editor.text.append("AB")
                editor.editor.setSelection(1)
                editor.getSystemService(InputMethodManager::class.java).updateSelection(editor.editor, 1, 1, -1, -1)
            }
            await(10_000) {
                assertTrue("A cursor move closed the panel", panel.isAiOpen)
                !panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled
            }
            onMain {
                assertTrue("The empty workspace must accept a new draft", panel.isAiEditing)
                assertTrue(panel.findViewById<TextView>(UiR.id.ai_result_text).text.isEmpty())
                assertTrue(panel.findViewById<TextView>(UiR.id.ai_draft_text).text.isEmpty())
                assertTrue(editor.editor.text.toString() == "AB")
                val empty = context.getString(UiR.string.ai_context_short_count, 0)
                assertTrue(walk(panel).filterIsInstance<TextView>().single { it.text.toString() == empty }.performClick())
                val labels = walk(panel).filterIsInstance<TextView>().map { it.text.toString() }.toSet()
                assertTrue("A cleared local workspace must show local history",
                    context.getString(UiR.string.ai_local_context_empty) in labels)
                assertTrue(context.getString(UiR.string.ai_context_transient) !in labels)
                assertTrue(walk(panel).none { it is android.widget.CheckBox })
                assertTrue(panel.findViewById<TextView>(UiR.id.ai_draft_text).performClick())
            }
            val answer = runKeyboardPrompt(entry.name, "after_cursor_move", "法国的首都是哪里？")
            assertTrue("巴黎" in answer)
            onMain {
                assertTrue(panel === keyboard() && panel.isAiOpen && editor.editor.text.toString() == "AB")
                assertTrue(panel.findViewById<View>(UiR.id.ai_insert_result).performClick())
            }
            await(15_000) { editor.editor.text.toString() == "A${answer}B" }
        }
    }

    @Test fun keyboardRejectsPreviewAsSoonAsModelRemovalBegins() = withSmallQwen { entry ->
        withOfflineKeyboard(entry) { editor ->
            runKeyboardPrompt(entry.name, "remove_before_insert", "中国的首都是哪里？")
            val removed = java.util.concurrent.CompletableFuture<Boolean>()
            onMain {
                val insert = keyboard().findViewById<View>(UiR.id.ai_insert_result)
                graph.localModels.remove(entry.release.id) { removed.complete(it) }
                // Click in the same main-loop turn, before the IME receives its posted model refresh.
                assertTrue(!graph.localModels.isInstalled(entry.release.id) && insert.isEnabled)
                assertTrue(insert.performClick())
                assertTrue("Removal must revoke the preview before the observer runs", keyboard().isAiOpen && !insert.isEnabled)
                assertTrue(keyboard().findViewById<TextView>(UiR.id.ai_result_text).text.isEmpty())
            }
            assertTrue(removed.get(15, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            onMain { assertTrue(editor.editor.text.isEmpty()) }
        }
    }

    @Test fun keyboardContinuesPastLocalContextAndTranscriptLimits() = withSmallQwen { entry ->
        withOfflineKeyboard(entry) { editor ->
            val panel = onMain { keyboard() }
            val detached = CountDownLatch(1)
            val observer = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) = Unit
                override fun onViewDetachedFromWindow(view: View) = detached.countDown()
            }
            onMain { panel.addOnAttachStateChangeListener(observer) }
            try {
                val transcript = mutableListOf<String>()
                for (turn in 1..12) {
                    val china = turn % 2 == 1
                    val question = if (china) "中国的首都是哪里？" else "法国的首都是哪里？"
                    val answer = runKeyboardPrompt(entry.name, "turn_$turn", question)
                    assertTrue("Unexpected answer on turn $turn", (if (china) "北京" else "巴黎") in answer)
                    transcript.add(context.getString(UiR.string.ai_user_message, question))
                    transcript.add(context.getString(UiR.string.ai_assistant_message, answer))
                    onMain {
                        assertTrue("Keyboard recreated on turn $turn", detached.count == 1L &&
                            keyboard() === panel && panel.isAiOpen && editor.editor.text.isEmpty())
                        val model = panel.findViewById<View>(UiR.id.ai_model_button)
                        assertTrue(model.contentDescription == model.context.getString(UiR.string.ai_switch_named_model, entry.name))
                    }
                    if (turn == 12) {
                        insertKeyboardPreview(editor, answer)
                        break
                    }
                    // Keep older explicit choices until Recent is pressed. Turn 11 drops the oldest pair.
                    when (turn) {
                        7 -> reviewRecentLocalTurns(panel, transcript, previouslySelectedFrom = 0)
                        10 -> reviewRecentLocalTurns(panel, transcript, previouslySelectedFrom = 2)
                        11 -> reviewRecentLocalTurns(panel, transcript, previouslySelectedFrom = 6)
                    }
                    onMain {
                        assertTrue(panel.findViewById<TextView>(UiR.id.ai_draft_text).performClick())
                        repeat(question.length) { panel.onAiDraftChanged(KeyboardAction.Backspace) }
                    }
                }
            } finally {
                onMain { panel.removeOnAttachStateChangeListener(observer) }
            }
        }
    }

    private fun reviewRecentLocalTurns(panel: ZeroInputView, transcript: List<String>, previouslySelectedFrom: Int) {
        fun press(label: Int) {
            fun button() = walk(panel).filterIsInstance<TextView>().singleOrNull {
                it.isEnabled && it.text == it.context.getString(label)
            }
            await(10_000) { button() != null }
            onMain { assertTrue(checkNotNull(button()).performClick()) }
        }
        val retained = transcript.takeLast(AiLimits.MAX_HISTORY_MESSAGES)
        fun checkSelection(start: Int) = onMain {
            val rows = walk(panel).filterIsInstance<android.widget.CheckBox>().toList()
            assertTrue("Unexpected retained transcript", rows.map { it.text.toString() } == retained)
            val indices = start until start + AiReference.MAX_CONTEXT_MESSAGES
            assertTrue("Unexpected selected history positions", rows.indices.filter { rows[it].isChecked } == indices.toList())
        }
        press(UiR.string.ai_context_review_latest)
        checkSelection(previouslySelectedFrom)
        press(UiR.string.ai_context_recent)
        checkSelection(retained.size - AiReference.MAX_CONTEXT_MESSAGES)
        onMain { assertTrue(!panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled) }
    }

    @Test fun keyboardContinuesAfterIdlePreviewAndUnsentDraft() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalIdleProbe") == "true")
        withPublicModel { entry ->
            withOfflineKeyboard(entry) { editor ->
                val panel = onMain { keyboard() }
                val first = "中国的首都是哪里？"
                val next = "法国的首都是哪里？"
                val answer = runKeyboardPrompt(entry.name, "before_idle", first)
                assertTrue("北京" in answer)
                verifyIdlePanel(panel, editor, entry, "preview")
                onMain {
                    assertTrue(panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled)
                    assertTrue(panel.findViewById<TextView>(UiR.id.ai_result_text).text.toString() == answer)
                    assertTrue(panel.findViewById<TextView>(UiR.id.ai_draft_text).performClick())
                    repeat(first.length) { panel.onAiDraftChanged(KeyboardAction.Backspace) }
                    panel.onAiDraftChanged(KeyboardAction.LiteralText(next))
                }
                verifyIdlePanel(panel, editor, entry, "draft")
                val followUp = submitKeyboardPrompt(entry.name, "after_idle", next)
                assertTrue("巴黎" in followUp && "北京" !in followUp)
                onMain { assertTrue(keyboard() === panel && panel.isAiOpen) }
                insertKeyboardPreview(editor, followUp)
            }
        }
    }

    private fun verifyIdlePanel(panel: ZeroInputView, editor: InputFixtureActivity, entry: LocalModelEntry, phase: String) {
        val worker = graph.localModels.worker
        await(10_000) { worker.activeModelId() == null }
        val interrupted = CountDownLatch(1)
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = interrupted.countDown()
        }
        fun checkPanel() = onMain {
            assertTrue(editor.hasWindowFocus() && editor.editor.text.isEmpty())
            assertTrue(keyboard() === panel && panel.isAttachedToWindow && panel.isAiOpen)
            val model = panel.findViewById<View>(UiR.id.ai_model_button)
            assertTrue(model.contentDescription == model.context.getString(UiR.string.ai_switch_named_model, entry.name))
        }
        checkPanel()
        onMain { panel.addOnAttachStateChangeListener(listener) }
        try {
            worker.observeUsage { if (worker.activeModelId() != null) interrupted.countDown() }.use {
                val before = Debug.getPss()
                val started = SystemClock.elapsedRealtime()
                // Exceed the text deadline without polling the UI or generating touch events.
                assertTrue("Keyboard detached or model started while idle", !interrupted.await(125, TimeUnit.SECONDS))
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("idle_phase", phase)
                    putLong("idle_ms", SystemClock.elapsedRealtime() - started)
                    putLong("before_idle_pss_kib", before)
                    putLong("after_idle_pss_kib", Debug.getPss())
                })
                checkPanel()
                assertTrue(interrupted.count == 1L && worker.activeModelId() == null)
            }
        } finally {
            onMain { panel.removeOnAttachStateChangeListener(listener) }
        }
    }

    private fun showsStatus(label: Int) = views().filterIsInstance<TextView>().any { it.text.toString() == it.context.getString(label) }

    @Test fun restartingTheSameEditorRevokesLocalGenerationAndPreviewButKeepsTheModel() = withPublicModel { entry ->
        withOfflineKeyboard(entry) { activity ->
            val field = activity.editor
            val imm = activity.getSystemService(InputMethodManager::class.java)
            val service = onMain { keyboardService(keyboard()) }
            val options = onMain { field.imeOptions }
            fun restart(flags: Int) {
                onMain {
                    if (field.imeOptions != flags) field.imeOptions = flags
                    imm.restartInput(field)
                }
            }
            fun verifyCleared() {
                val panel = keyboard()
                assertTrue("Binding change must not require a new IME service", keyboardService(panel) === service)
                assertTrue(field.text.isEmpty())
                assertTrue(panel.findViewById<TextView>(UiR.id.ai_draft_text).text.isEmpty())
                assertTrue(panel.findViewById<TextView>(UiR.id.ai_result_text).text.isEmpty())
                assertTrue(!panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled)
            }
            fun reopen() {
                clickView("reopen local panel") { it.contentDescription == it.context.getString(UiR.string.ai_open) }
                await(15_000) {
                    keyboard().isAiEditing && keyboard().findViewById<View>(UiR.id.ai_model_button).let {
                        it.contentDescription == it.context.getString(UiR.string.ai_switch_named_model, entry.name)
                    }
                }
                onMain { verifyCleared() }
            }

            val submit = onMain {
                keyboard().onAiDraftChanged(KeyboardAction.LiteralText("List the integers from 1 to 200 in order."))
                walk(keyboard()).filterIsInstance<TextView>().single { it.text == it.context.getString(UiR.string.ai_submit) }
            }
            await(15_000) { submit.isEnabled }
            onMain { assertTrue(submit.performClick() && !submit.isEnabled) }
            await(90_000) { showsStatus(UiR.string.ai_generating) && graph.localModels.worker.activeModelId() == entry.release.id }
            // Same package, view, text, flags and cursor. Only the Android binding changes.
            restart(options)
            await(10_000) { views().filterIsInstance<ZeroInputView>().singleOrNull()?.isAiOpen == false }
            reopen()
            await(15_000) { graph.localModels.worker.activeModelId() == null }
            instrumentation.waitForIdleSync()
            onMain { verifyCleared() }
            assertTrue("巴黎" in runKeyboardPrompt(entry.name, "after_restart", "法国的首都是哪里？"))

            restart(options or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
            await(10_000) {
                views().any { it.contentDescription == it.context.getString(UiR.string.ai_entry_unavailable) } &&
                    !keyboard().isAiOpen
            }
            onMain { verifyCleared() }
            restart(options)
            reopen()
            assertTrue("北京" in runKeyboardPrompt(entry.name, "after_reauthorization", "中国的首都是哪里？"))
            onMain { assertTrue(field.text.isEmpty()) }
        }
    }

    @Test fun criticalMemoryDuringGenerationKeepsTheLocalKeyboardForRetry() = withPublicModel { entry ->
        check(shell("getprop ro.kernel.qemu").trim() == "1")
        withOfflineKeyboard(entry) { editor ->
            val panel = onMain { keyboard() }
            val draft = "List the integers from 1 to 200 in order."
            val submit = onMain {
                panel.onAiDraftChanged(KeyboardAction.LiteralText(draft))
                walk(panel).filterIsInstance<TextView>().single { it.text == it.context.getString(UiR.string.ai_submit) }
            }
            await(15_000) { submit.isEnabled }
            onMain { assertTrue(submit.performClick() && !submit.isEnabled) }
            await(90_000) { showsStatus(UiR.string.ai_generating) && graph.localModels.worker.activeModelId() == entry.release.id }
            // Deliver the Android memory signal to this disposable test process without exhausting the device.
            val signalled = SystemClock.elapsedRealtime()
            check(shell("am send-trim-memory ${context.packageName} RUNNING_CRITICAL").isBlank())
            await(15_000) { submit.isEnabled && graph.localModels.worker.activeModelId() == null }
            recordResponseTime(entry.name, "pressure_to_retry_enabled", signalled)
            onMain {
                assertTrue(keyboard() === panel && panel.isAiOpen && editor.editor.text.isEmpty())
                assertTrue("Expected low-memory feedback", showsStatus(UiR.string.ai_local_low_memory))
                val draftView = panel.findViewById<TextView>(UiR.id.ai_draft_text)
                assertTrue(draftView.text.toString() == draft)
                assertTrue(!panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled)
                assertTrue(draftView.performClick() && panel.isAiEditing)
                repeat(draft.length) { panel.onAiDraftChanged(KeyboardAction.Backspace) }
                assertTrue(draftView.text.isEmpty())
            }
            val result = runKeyboardPrompt(entry.name, "after_pressure", "法国的首都是哪里？")
            assertTrue("巴黎" in result)
            onMain { assertTrue(keyboard() === panel && panel.isAiOpen && editor.editor.text.isEmpty()) }
        }
    }

    @Test fun queuedLocalTimeoutKeepsTheKeyboardDraftForExplicitRetry() = withPublicModel { entry ->
        withOfflineKeyboard(entry) { editor ->
            val panel = onMain { keyboard() }
            val draft = "法国的首都是哪里？"
            val submit = onMain {
                panel.onAiDraftChanged(KeyboardAction.LiteralText(draft))
                walk(panel).filterIsInstance<TextView>().single { it.text == context.getString(UiR.string.ai_submit) }
            }
            await(15_000) { submit.isEnabled }
            // Hold a cancelled reader's cleanup across the real production deadline without opening a second reader.
            val cleanup = CountDownLatch(1)
            val previous = checkNotNull(graph.localModels.worker.submitText(entry.release.id, 120_000) {
                cleanup.await(150, TimeUnit.SECONDS)
            })
            try {
                previous.cancel()
                onMain { assertTrue(submit.performClick() && !submit.isEnabled) }
                await(5_000) { showsStatus(UiR.string.ai_local_preparing) }
                assertTrue(!cleanup.await(122, TimeUnit.SECONDS))
            } finally { cleanup.countDown() }
            await(10_000) { submit.isEnabled }
            onMain {
                assertTrue(keyboard() === panel && panel.isAiOpen && editor.editor.text.isEmpty())
                val result = panel.findViewById<TextView>(UiR.id.ai_result_text)
                assertTrue("The timeout should be visible", result.isShown)
                assertTrue("The keyboard should report timeout", result.text.toString() == result.context.getString(UiR.string.ai_local_generation_timeout))
                assertTrue(panel.findViewById<TextView>(UiR.id.ai_draft_text).text.toString() == draft)
                assertTrue(!panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled)
                assertTrue(submit.performClick() && !submit.isEnabled)
            }
            await(RESPONSE_TIMEOUT_MILLIS) { panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled }
            onMain {
                assertTrue(keyboard() === panel && panel.isAiOpen && editor.editor.text.isEmpty())
                assertTrue("巴黎" in panel.findViewById<TextView>(UiR.id.ai_result_text).text)
            }
        }
    }

    @Test fun assistantKeepsAnOversizedLocalRequestAvailableToEdit() = withSmallQwen { entry ->
        val assistant = launchAssistant()
        try {
            selectLocalModel(entry.name)
            val draft = "丙丁".repeat(1200)
            val result = runAssistantPrompt(assistant, entry.name, "over_token_limit", draft)
            assertTrue(result.isEmpty())
            await(10_000) { showsStatus(UiR.string.ai_assistant_local_input_limit) }
            clickView("current local model") {
                it.contentDescription == it.context.getString(UiR.string.ai_switch_named_model, entry.name)
            }
            clickView("already selected model") { it is TextView && it.text == entry.name }
            await(5_000) { assistant.hasWindowFocus() }
            onMain { assertTrue("Reselecting the model discarded the queued draft", showsStatus(UiR.string.ai_queue_edit)) }
            click(UiR.string.ai_queue_edit)
            await(10_000) { assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt).text.toString() == draft }
            val answer = runAssistantPrompt(assistant, entry.name, "shortened_retry", "中国的首都是哪里？")
            assertTrue("北京" in answer)
        } finally { onMain { assistant.finish() } }
    }

    @Test fun longSavedLocalHistoryCanBeReducedAndRetriedWithoutClosingTheKeyboard() = withSmallQwen { entry ->
        val chats = graph.localAiConversations
        check(chats.listSummaries().isEmpty()) { "Use a disposable installation" }
        val messages = listOf(
            AiMessage(AiRole.USER, "甲乙".repeat(1200)), AiMessage(AiRole.ASSISTANT, "收到"),
            AiMessage(AiRole.USER, "丙丁".repeat(1200)), AiMessage(AiRole.ASSISTANT, "好的"),
        )
        val chat = AiConversation(title = "Public offline history", messages = messages)
        save(AiConfiguration(enabled = true, saveConversations = true))
        try {
            chats.upsert(chat)
            withOfflineKeyboard(entry) { editor ->
                val panel = onMain { keyboard() }
                fun button(text: String) = walk(panel).filterIsInstance<TextView>().singleOrNull {
                    it.isEnabled && it.text.toString() == text
                }
                fun press(text: String) {
                    await(15_000) { button(text) != null }
                    onMain { assertTrue(checkNotNull(button(text)).performClick()) }
                }
                fun openHistory(count: Int) = press(context.getString(UiR.string.ai_context_short_count, count))
                press(context.getString(UiR.string.ai_conversations_title))
                press(chat.title)
                openHistory(3)
                await(10_000) { button(context.getString(UiR.string.ai_local_context_clear)) != null }
                onMain {
                    val choices = walk(panel).filterIsInstance<android.widget.CheckBox>().toList()
                    assertTrue(choices.size == 4 && !choices.first().isEnabled && choices.drop(1).all { it.isChecked })
                    assertTrue(walk(panel).filterIsInstance<TextView>().any {
                        it.text.toString() == context.getString(UiR.string.ai_local_context_count, 3, 12, 2404, 4096)
                    })
                    assertTrue(panel.findViewById<TextView>(UiR.id.ai_draft_text).performClick())
                }
                val draft = "法国的首都是哪里？"
                onMain { panel.onAiDraftChanged(KeyboardAction.LiteralText(draft)) }
                press(context.getString(UiR.string.ai_submit))
                await(RESPONSE_TIMEOUT_MILLIS) {
                    check(panel === keyboard() && panel.isAiOpen)
                    showsStatus(UiR.string.ai_local_input_limit)
                }
                onMain {
                    assertTrue(panel.findViewById<TextView>(UiR.id.ai_draft_text).text.toString() == draft)
                    assertTrue(!panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled && editor.editor.text.isEmpty())
                }
                openHistory(3)
                press(context.getString(UiR.string.ai_local_context_clear))
                val answer = submitKeyboardPrompt(entry.name, "retry_after_context_limit", draft)
                assertTrue("巴黎" in answer)
                onMain { assertTrue(panel === keyboard() && panel.isAiOpen && editor.editor.text.isEmpty()) }
                insertKeyboardPreview(editor, answer)
            }
        } finally {
            chats.listSummaries().firstOrNull { it.id == chat.id }?.let { chats.delete(it) }
        }
    }

    @Test fun offlineKeyboardInsertsOnlyAfterExplicitConfirmation() = withPublicModel(allowDownloaded = true) { entry ->
        withOfflineKeyboard(entry) { editor ->
            val preview = runKeyboardPrompt(entry.name, "question", "What is the capital of France?")
            assertTrue(preview.contains("Paris", ignoreCase = true))
            insertKeyboardPreview(editor, preview)
        }
    }

    @Test fun offlineKeyboardRewritesTheEnglishDraftBeforeExplicitInsertion() = withPublicModel { entry ->
        withOfflineKeyboard(entry) { editor ->
            click(UiR.string.ai_action_rewrite)
            onMain {
                val rewriteLabel = context.getString(UiR.string.ai_action_rewrite)
                val rewrite = walk(keyboard()).filterIsInstance<TextView>().single { it.text == rewriteLabel }
                assertTrue("The keyboard must select Rewrite", rewrite.isSelected)
            }
            val draft = "Maple Library, Tuesday, 2:20 p.m. Three blue pens to bring. Also bring the sign-up form."
            val edited = runKeyboardPrompt(entry.name, "rewrite_en", draft)
            assertEnglishMeetingRewrite(draft, edited)
            insertKeyboardPreview(editor, edited)
        }
    }

    private fun assertEnglishMeetingRewrite(draft: String, edited: String) {
        assertTrue("Rewrite must return a changed draft", edited.isNotBlank() && edited.trim() != draft)
        assertTrue("Rewrite must keep the weekday", Regex("\\b(?:Tuesday|Tue)\\b", RegexOption.IGNORE_CASE).containsMatchIn(edited))
        val time = Regex("14:20|2:20\\s*(?:p\\.?m\\.?|in the afternoon)", RegexOption.IGNORE_CASE)
        assertTrue("Rewrite must keep the time", time.containsMatchIn(edited))
        assertTrue("Rewrite must keep the place", edited.contains("Maple Library", ignoreCase = true))
        val quantity = Regex("\\b(?:three|3) blue pens\\b", RegexOption.IGNORE_CASE)
        assertTrue("Rewrite must keep the number and color", quantity.containsMatchIn(edited))
        val form = Regex("\\b(?:sign[- ]?up|registration) form\\b", RegexOption.IGNORE_CASE)
        assertTrue("Rewrite must keep the form", form.containsMatchIn(edited))
    }

    // Run prepare, verify and afterRemoval on one disposable offline emulator, rebooting between stages.
    @Test fun independentChoicesSurviveEmulatorReboot() {
        val arguments = InstrumentationRegistry.getArguments()
        val stage = arguments.getString("publicLocalModelReboot")
        assumeTrue(stage in listOf("prepare", "verify", "afterRemoval"))
        check(shell("getprop ro.kernel.qemu").trim() == "1" && "Active default network: none" in shell("dumpsys connectivity"))
        val assistant = LocalModelCatalog.entries.single { it.release.id == "qwen3-1-7b" }
        val keyboardEntry = LocalModelCatalog.entries.single { it.release.id == "qwen3-0-6b" }
        val config = graph.aiConfiguration.read()
        check(!config.saveConversations && !config.networkAllowed && !config.hasActiveKey())
        val prepare = stage == "prepare"
        if (prepare) {
            check(!config.enabled && graph.settings.assistantModel.selection == null &&
                graph.settings.keyboardModel.selection == null && !graph.settings.localAiEnabled)
            for (entry in listOf(keyboardEntry, assistant)) {
                check(graph.localModels.store.installed(entry.release.id) == null)
                installPublicModel(entry)
            }
            graph.localModels.refresh()
            onMain { graph.settings.localAiEnabled = true }
            save(AiConfiguration(enabled = true))
            await(15_000) { listOf(keyboardEntry, assistant).all { graph.localModels.isInstalled(it.release.id) } }
        } else {
            val previousBoot = checkNotNull(arguments.getString("previousBootCount")).toInt()
            check(previousBoot >= 0 && shell("settings get global boot_count").trim().toInt() > previousBoot)
            check(config.enabled && graph.settings.localAiEnabled)
            assertTrue(graph.settings.keyboardModel.selection == keyboardEntry.release.id)
            if (stage == "afterRemoval") {
                verifyIndependentRemoval(assistant, keyboardEntry)
                return
            }
            assertTrue(graph.settings.assistantModel.selection == assistant.release.id)
        }
        val activity = launchAssistant()
        try {
            if (prepare) selectLocalModel(assistant.name)
            await(15_000) {
                views().any { it.contentDescription == it.context.getString(UiR.string.ai_switch_named_model, assistant.name) } &&
                    activity.findViewById<View>(UiR.id.ai_assistant_send).isEnabled
            }
            onMain {
                val draft = activity.findViewById<EditText>(UiR.id.ai_assistant_prompt)
                assertTrue(draft.text.isEmpty())
                if (prepare) draft.setText("Unsaved public assistant draft")
            }
            if (!prepare) assertTrue("巴黎" in runAssistantPrompt(activity, assistant.name, "reboot", "法国的首都是哪里？"))
        } finally { onMain { activity.finish() } }
        await(10_000) { activity.isDestroyed }
        withOfflineKeyboard(keyboardEntry, choose = prepare) { editor ->
            onMain {
                assertTrue(keyboard().findViewById<TextView>(UiR.id.ai_draft_text).text.isEmpty())
                if (prepare) keyboard().onAiDraftChanged(KeyboardAction.LiteralText("Unsaved public keyboard draft"))
            }
            if (!prepare) assertTrue("北京" in runKeyboardPrompt(keyboardEntry.name, "reboot", "中国的首都是哪里？"))
            onMain { assertTrue(editor.editor.text.isEmpty()) }
            assertTrue(graph.settings.assistantModel.selection == assistant.release.id)
            assertTrue(graph.settings.keyboardModel.selection == keyboardEntry.release.id)
        }
        if (!prepare) {
            removeFromSettings(assistant)
            assertTrue(graph.settings.assistantModel.selection == "")
            assertTrue(graph.settings.keyboardModel.selection == keyboardEntry.release.id)
            assertTrue(graph.localModels.isInstalled(keyboardEntry.release.id))
        }
    }

    private fun verifyIndependentRemoval(removed: LocalModelEntry, retained: LocalModelEntry) {
        assertTrue(graph.settings.assistantModel.selection == "")
        assertTrue(graph.localModels.store.installed(removed.release.id) == null)
        graph.localModels.refresh()
        await(15_000) { graph.localModels.isInstalled(retained.release.id) }
        verifyEmptyLocalAssistant()
        withOfflineKeyboard(retained, choose = false) { editor ->
            assertTrue("巴黎" in runKeyboardPrompt(retained.name, "after_removal", "法国的首都是哪里？"))
            onMain { assertTrue(editor.editor.text.isEmpty()) }
        }
        // Reinstalling the same public weights must not restore a forgotten choice.
        installPublicModel(removed)
        graph.localModels.refresh()
        await(15_000) { graph.localModels.isInstalled(removed.release.id) }
        verifyEmptyLocalAssistant()
        assertTrue(graph.settings.assistantModel.selection == "")
        assertTrue(graph.settings.keyboardModel.selection == retained.release.id)
    }

    private fun verifyEmptyLocalAssistant() {
        val activity = launchAssistant()
        try {
            await(15_000) {
                activity.hasWindowFocus() && views().filterIsInstance<TextView>().any {
                    it.text == it.context.getString(R.string.local_model_route_setup)
                }
            }
            onMain {
                assertTrue(views().filterIsInstance<TextView>().any {
                    it.isEnabled && it.text == it.context.getString(UiR.string.ai_local_choose_model)
                })
                assertTrue(!activity.findViewById<View>(UiR.id.ai_assistant_send).isEnabled)
                assertTrue(activity.findViewById<EditText>(UiR.id.ai_assistant_prompt).text.isEmpty())
                assertTrue(activity.findViewById<TextView>(UiR.id.ai_assistant_result).text.isEmpty())
            }
        } finally { onMain { activity.finish() } }
        await(10_000) { activity.isDestroyed }
    }

    private fun withOfflineKeyboard(entry: LocalModelEntry, choose: Boolean = true, work: (InputFixtureActivity) -> Unit) {
        val original = shell("settings get secure default_input_method").trim()
        val ime = "${context.packageName}/dev.zeroinput.ime.ZeroInputService"
        shell("ime enable $ime")
        check("selected" in shell("ime set $ime"))
        val editor = instrumentActivity(InputFixtureActivity::class.java, ordinaryEditor = true)
        try {
            await(15_000) { editor.hasWindowFocus() && editor.getSystemService(InputMethodManager::class.java).isActive(editor.editor) }
            clickView("open keyboard AI") { it.contentDescription == it.context.getString(UiR.string.ai_open) }
            await(15_000) { views().filterIsInstance<ZeroInputView>().singleOrNull()?.isAiEditing == true }
            if (choose) selectLocalModel(entry.name)
            await(15_000) {
                keyboard().isAiEditing && keyboard().findViewById<View>(UiR.id.ai_model_button).let {
                    it.contentDescription == it.context.getString(UiR.string.ai_switch_named_model, entry.name)
                }
            }
            graph.engineExecutor.submit {}.get(15, TimeUnit.SECONDS)
            instrumentation.waitForIdleSync()
            work(editor)
        } finally {
            onMain { editor.finish() }
            if (original.matches(Regex("[A-Za-z0-9._]+/[A-Za-z0-9._]+"))) shell("ime set $original")
        }
    }

    private fun runKeyboardPrompt(model: String, operation: String, text: String): String {
        onMain { keyboard().onAiDraftChanged(KeyboardAction.LiteralText(text)) }
        return submitKeyboardPrompt(model, operation, text)
    }

    private fun submitKeyboardPrompt(model: String, operation: String, text: String): String {
        fun submitButton() = walk(keyboard()).filterIsInstance<TextView>().single {
            it.text == it.context.getString(UiR.string.ai_submit)
        }
        val panel = onMain { keyboard() }
        val submit = onMain { submitButton() }
        await(15_000) { submit.isEnabled }
        val started = SystemClock.elapsedRealtime()
        onMain {
            val draft = keyboard().findViewById<TextView>(UiR.id.ai_draft_text)
            assertTrue("The keyboard must display the submitted draft", draft.text.toString() == text)
            assertTrue("The offline keyboard request must start", submit.performClick() && !submit.isEnabled)
        }
        await(RESPONSE_TIMEOUT_MILLIS) {
            val view = keyboard()
            check(view === panel && view.isAiOpen) { "The local keyboard panel closed during generation" }
            view.findViewById<View>(UiR.id.ai_insert_result).isEnabled ||
                (submit.isEnabled && view.findViewById<TextView>(UiR.id.ai_result_text).text.isNotBlank())
        }
        recordResponseTime(model, operation, started)
        return onMain {
            val view = keyboard()
            assertTrue("The offline keyboard must return an insertable preview",
                view.findViewById<View>(UiR.id.ai_insert_result).isEnabled)
            view.findViewById<TextView>(UiR.id.ai_result_text).text.toString()
        }
    }

    private fun insertKeyboardPreview(editor: InputFixtureActivity, preview: String) {
        onMain { assertTrue("Preview must leave the source editor empty", editor.editor.text.isEmpty()) }
        await(15_000) { keyboard().findViewById<View>(UiR.id.ai_insert_result)?.isEnabled == true }
        onMain { assertTrue(keyboard().findViewById<View>(UiR.id.ai_insert_result).performClick()) }
        await(15_000) { editor.editor.text.toString() == preview }
    }

    @Test fun checkingAnInstalledModelDetectsAndRecoversFromSameSizeCorruption() = withPublicModel { entry ->
        val models = graph.localModels
        val id = entry.release.id
        val file = checkNotNull(models.store.acquire(id) { false }).use { it.files.last() }
        fun flipLastByte() = RandomAccessFile(file, "rw").use { data ->
            val position = data.length() - 1
            data.seek(position)
            val original = data.readUnsignedByte()
            data.seek(position)
            data.writeByte(original xor 1)
        }
        fun hasStatus(label: Int) = views().filterIsInstance<TextView>().any { it.text.endsWith(it.context.getString(label)) }
        ActivityScenario.launch(LocalModelSettingsActivity::class.java).use {
            await(10_000) { hasStatus(R.string.local_model_installed) }
            flipLastByte()
            click(R.string.local_model_check)
            await(90_000) { hasStatus(R.string.local_model_damaged) && !models.isInstalled(id) }
            assertTrue(models.installedChatModels().none { it.release.id == id })
            assertTrue(file.isFile)
            flipLastByte()
            click(R.string.local_model_check)
            await(90_000) { hasStatus(R.string.local_model_installed) && models.isInstalled(id) }
            assertTrue(models.installedChatModels().any { it.release.id == id })
        }
    }

    @Test fun damagedSpeechTableRequiresConfirmationBeforeAnotherDownload() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicSpeechRepairProbe") == "true")
        check("Active default network: none" in shell("dumpsys connectivity"))
        val models = graph.localModels
        val id = LocalModelCatalog.DICTATION_ID
        val entry = LocalModelCatalog.entries.single { it.release.id == id }
        check(models.store.status(id) == LocalModelStore.Status(null, false))
        val fixtures = context.noBackupFilesDir.resolve("local-model-cpu-probe")
        try {
            models.store.install(entry.release, { fixtures.resolve(it.name).inputStream() }, {}, { false }, {})
            models.refresh()
            await(15_000) { models.isInstalled(id) }
            val table = checkNotNull(models.store.acquire(id) { false }).use { it.files.last() }
            check(table.delete())
            ActivityScenario.launch<LocalModelSettingsActivity>(LocalModelSettingsActivity.voiceInput(context)).use {
                await(10_000) {
                    !models.isInstalled(id) && models.status(id)?.failedCheck == true &&
                        views().filterIsInstance<TextView>().any { it.text.endsWith(it.context.getString(R.string.local_model_damaged)) }
                }
                clickView("download the damaged model again") {
                    it.contentDescription == it.context.getString(R.string.local_model_download_named, entry.name)
                }
                await(10_000) { views().filterIsInstance<TextView>().any {
                    it.id == android.R.id.message && it.text.contains(checkNotNull(entry.source).license.displayName)
                } }
                click(R.string.cancel)
                assertTrue(models.store.installed(id) == entry.release && !table.exists())
            }
        } finally {
            models.store.remove(id)
            models.refresh()
        }
    }

    private fun removeFromSettings(entry: LocalModelEntry) {
        ActivityScenario.launch(LocalModelSettingsActivity::class.java).use {
            clickView("remove installed model") {
                it.contentDescription == it.context.getString(R.string.local_model_remove_named, entry.name)
            }
            clickView("confirm model removal") {
                it is TextView && it.contentDescription == null && it.text == it.context.getString(R.string.local_model_remove)
            }
            val id = entry.release.id
            await(15_000) {
                !graph.localModels.isInstalled(id) && graph.settings.keyboardModel.selection != id &&
                    graph.settings.assistantModel.selection != id
            }
        }
    }

    @Test fun settingsRemoveModelWhileAnExistingReaderKeepsItsLease() = withPublicModel { entry ->
        val id = entry.release.id
        val lease = checkNotNull(graph.localModels.store.acquire(id) { false })
        val files = lease.files
        onMain {
            graph.settings.keyboardModel.selection = id
            graph.settings.assistantModel.selection = id
        }
        lease.use {
            removeFromSettings(entry)
            assertTrue(graph.settings.keyboardModel.selection == "")
            assertTrue(graph.settings.assistantModel.selection == "")
            assertTrue(files.all { it.isFile })
            assertTrue(graph.localModels.store.acquire(id) { false } == null)
        }
        assertTrue(files.none { it.exists() })
    }

    @Test fun firstMicrophonePermissionRequiresANewHold() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalSpeechUiProbe") == "true")
        val args = InstrumentationRegistry.getArguments()
        val downloaded = args.getString("useDownloadedPublicModel") == "true"
        if (downloaded || args.getString("publicLocalSpeechInjection") == "true") {
            check(shell("getprop ro.kernel.qemu").trim() == "1")
            check("Active default network: none" in shell("dumpsys connectivity"))
        }
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_DENIED)
        val release = LocalModelCatalog.entries.single { it.release.id == LocalModelCatalog.DICTATION_ID }.release
        check(graph.localModels.store.installed(release.id) == if (downloaded) release else null)
        val previous = graph.settings.localDictationEnabled
        val originalIme = shell("settings get secure default_input_method").trim()
        val ime = "${context.packageName}/dev.zeroinput.ime.ZeroInputService"
        val fixtures = context.noBackupFilesDir.resolve("local-model-cpu-probe")
        try {
            if (!downloaded) graph.localModels.store.install(release, { fixtures.resolve(it.name).inputStream() }, {}, { false }, {})
            graph.localModels.refresh()
            await(15_000) { graph.localModels.isInstalled(release.id) }
            onMain { graph.settings.localDictationEnabled = true }
            shell("ime enable $ime")
            check("selected" in shell("ime set $ime"))
            val editor = instrumentActivity(InputFixtureActivity::class.java, ordinaryEditor = true)
            try { verifyPermissionAndRecording(editor) } finally { onMain { editor.finish() } }
        } finally {
            onMain { graph.settings.localDictationEnabled = previous }
            if (!downloaded) graph.localModels.store.remove(release.id)
            graph.localModels.refresh()
            if (originalIme.matches(Regex("[A-Za-z0-9._]+/[A-Za-z0-9._]+"))) shell("ime set $originalIme")
        }
    }

    private fun verifyPermissionAndRecording(editor: InputFixtureActivity) {
        val arguments = InstrumentationRegistry.getArguments()
        fun microphone() = views().firstOrNull { it.contentDescription == it.context.getString(UiR.string.dictation_hold) }
        fun requestPermission(attempt: Int) {
            await(15_000) { editor.hasWindowFocus() && microphone() != null }
            // Wait for the system dialog transition and transient permission feedback to leave the key.
            instrumentation.waitForIdleSync()
            SystemClock.sleep(if (attempt == 1) 500 else 3_000)
            val point = onMain { spaceCenter(checkNotNull(microphone())) }
            val down = SystemClock.uptimeMillis()
            tapEvent(point, down, MotionEvent.ACTION_DOWN)
            try { await(15_000) { !editor.hasWindowFocus() } }
            finally { tapEvent(point, down, MotionEvent.ACTION_UP) }
            instrumentation.sendStatus(0, Bundle().apply { putInt("dictation_permission_prompt", attempt) })
        }
        await(15_000) { editor.hasWindowFocus() && microphone() != null }
        DeviceTouch.tapVisible { checkNotNull(microphone()) }
        await(5_000) { editor.editor.text.toString() == " " && editor.hasWindowFocus() }
        onMain { editor.editor.text.clear() }
        requestPermission(1)
        if (arguments.getString("publicLocalSpeechDenyFirst") == "true") {
            await(30_000) {
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_DENIED &&
                    editor.hasWindowFocus() && microphone() != null
            }
            onMain { assertTrue(editor.editor.text.isEmpty()) }
            instrumentation.sendStatus(0, Bundle().apply { putInt("dictation_permission_denied_without_text", 1) })
            requestPermission(2)
        }
        await(30_000) { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
        await(15_000) { editor.hasWindowFocus() && microphone() != null }
        SystemClock.sleep(3_000)
        val position = onMain {
            assertTrue(editor.editor.text.isEmpty())
            spaceCenter(checkNotNull(microphone()))
        }
        when {
            arguments.getString("publicLocalSpeechInjection") == "true" -> verifyPublicRecording(editor, ::microphone)
            arguments.getString("publicLocalSilentMic") == "true" -> {
                verifySilentRecorder(editor, position, ::microphone)
                if (arguments.getString("publicLocalSpeechInterruptions") == "true") {
                    verifyRecordingBoundaries(editor, ::microphone)
                }
            }
        }
    }

    private fun recording() = checkNotNull(context.getSystemService(AudioManager::class.java))
        .activeRecordingConfigurations.any { it.clientAudioSource == MediaRecorder.AudioSource.VOICE_RECOGNITION }

    private fun verifyPublicRecording(editor: InputFixtureActivity, microphone: () -> View?) {
        fun idle() = !recording() && graph.localModels.worker.activeModelId() == null
        assertTrue("Granting microphone permission must leave the recorder idle", idle())
        val expected = "开放时间早上9点至下午5点。"
        val longHold = InstrumentationRegistry.getArguments().getString("publicLocalSpeechLongHold") == "true"
        repeat(2) { attempt ->
            await(10_000) { editor.hasWindowFocus() && microphone() != null && idle() }
            withHeldMicrophone(microphone, ::recording) {
                // The host streams the 5.6 s Mandarin fixture at 44.1 kHz in blocking mode.
                instrumentation.sendStatus(0, Bundle().apply { putInt("dictation_recording_ready", 1) })
                // Keep the first capture near the 30 s limit, then check a normal follow-up.
                SystemClock.sleep(if (longHold && attempt == 0) 27_000 else 6_200)
                assertTrue(recording())
                onMain { assertTrue(editor.editor.text.toString() == expected.repeat(attempt)) }
            }
            val released = SystemClock.elapsedRealtime()
            await(60_000) { idle() && editor.editor.text.length > expected.length * attempt }
            onMain {
                val committed = editor.editor.text.toString()
                assertTrue("Expected exactly one public transcript per hold", committed == expected.repeat(attempt + 1))
            }
            instrumentation.sendStatus(0, Bundle().apply {
                putLong("dictation_release_to_commit_ms", SystemClock.elapsedRealtime() - released)
            })
        }
    }

    private fun verifySilentRecorder(editor: InputFixtureActivity, position: Point, microphone: () -> View?) {
        fun idle() = !recording() && graph.localModels.worker.activeModelId() == null
        assertTrue("Granting microphone permission must leave the recorder idle", idle())
        withHeldMicrophone(microphone, ::recording) { down ->
            val above = Point(position.x, position.y - onMain { checkNotNull(microphone()).height })
            tapEvent(above, down, MotionEvent.ACTION_MOVE)
            await(7_000) { idle() }
        }
        for (finish in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
            val down = SystemClock.uptimeMillis()
            tapEvent(position, down, MotionEvent.ACTION_DOWN)
            var closedGesture = false
            try {
                await(7_000) {
                    recording() && views().filterIsInstance<TextView>().any {
                        it.text == it.context.getString(UiR.string.dictation_elapsed_description, 0)
                    }
                }
                onMain { assertTrue(editor.editor.text.isEmpty()) }
                SystemClock.sleep(400)
                if (finish == MotionEvent.ACTION_UP) {
                    val noSpeech = editor.getString(R.string.local_dictation_no_speech)
                    val feedback = instrumentation.uiAutomation.executeAndWaitForEvent({
                        tapEvent(position, down, finish)
                        closedGesture = true
                    }, { event ->
                        event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                            event.packageName == context.packageName && event.text.any { it.toString() == noSpeech }
                    }, 7_000)
                    feedback.recycle()
                    SystemClock.sleep(4_000)
                } else {
                    tapEvent(position, down, finish)
                    closedGesture = true
                }
            } finally {
                if (!closedGesture) tapEvent(position, down, MotionEvent.ACTION_CANCEL)
            }
            await(7_000) { idle() && microphone() != null }
            onMain { assertTrue(editor.editor.text.isEmpty()) }
        }
    }

    /** Dedicated silent emulator only. Keep the pointer down until the IME has revoked capture. */
    private fun verifyRecordingBoundaries(activity: InputFixtureActivity, microphone: () -> View?) {
        val original = activity.editor
        val container = onMain { original.parent as ViewGroup }
        val imm = checkNotNull(activity.getSystemService(InputMethodManager::class.java))
        val models = graph.localModels
        val id = LocalModelCatalog.DICTATION_ID
        val settings = graph.settings
        val learning = settings.learningEnabled
        val incognito = settings.incognitoMode
        val fields = mutableListOf<EditText>()
        fun idle() = !recording() && models.worker.activeModelId() == null
        fun verifyField(field: EditText, allowed: Boolean) {
            await(10_000) {
                field.hasFocus() && imm.isActive(field) && idle() &&
                    views().filterIsInstance<ZeroInputView>().singleOrNull()?.dictationSurfaceAvailable == allowed &&
                    (microphone() != null) == allowed
            }
            onMain { assertTrue(original.text.isEmpty() && fields.all { it.text.isEmpty() }) }
        }
        fun switch(type: Int, allowed: Boolean, options: Int = 0) {
            val field = onMain {
                EditText(activity).apply {
                    inputType = type
                    imeOptions = options
                    isSaveEnabled = false
                    container.addView(this)
                    fields.add(this)
                    check(requestFocus())
                    imm.showSoftInput(this, 0)
                }
            }
            verifyField(field, allowed)
        }
        fun interrupt(action: () -> Unit) {
            withHeldMicrophone(microphone, ::recording) {
                assertTrue(models.worker.activeModelId() == id)
                action()
                await(7_000) { idle() }
            }
            onMain { assertTrue(original.text.isEmpty() && fields.all { it.text.isEmpty() }) }
        }
        try {
            verifyField(original, true)
            interrupt { awaitRecordingTimeout(activity) }
            SystemClock.sleep(4_000)
            verifyField(original, true)
            interrupt { switch(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, false) }
            switch(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, true)
            interrupt { switch(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, false) }
            switch(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI, true)
            interrupt { switch(InputType.TYPE_CLASS_TEXT, false, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) }
            onMain { settings.learningEnabled = false }
            switch(InputType.TYPE_CLASS_TEXT, true)
            interrupt { onMain { settings.incognitoMode = true } }
            verifyField(fields.last(), false)
            onMain { settings.incognitoMode = false }
            verifyField(fields.last(), true)
            interrupt { onMain { settings.localDictationEnabled = false } }
            verifyField(fields.last(), false)
            onMain { settings.localDictationEnabled = true }
            verifyField(fields.last(), true)
            val files = checkNotNull(models.store.acquire(id) { false }).use { it.files }
            interrupt {
                val removed = CountDownLatch(1)
                models.remove(id) { if (it) removed.countDown() }
                assertTrue(removed.await(10, TimeUnit.SECONDS))
            }
            verifyField(fields.last(), false)
            assertTrue(files.none { it.exists() })
        } finally {
            onMain {
                fields.forEach(container::removeView)
                settings.incognitoMode = incognito
                settings.learningEnabled = learning
            }
        }
    }

    private fun withHeldMicrophone(microphone: () -> View?, recording: () -> Boolean, work: (Long) -> Unit) {
        val position = onMain {
            spaceCenter(checkNotNull(microphone()))
        }
        val down = SystemClock.uptimeMillis()
        tapEvent(position, down, MotionEvent.ACTION_DOWN)
        try {
            await(7_000, recording)
            work(down)
        } finally { tapEvent(position, down, MotionEvent.ACTION_UP) }
    }

    private fun awaitRecordingTimeout(activity: InputFixtureActivity) {
        val expected = activity.getString(R.string.local_dictation_timed_out)
        val start = SystemClock.elapsedRealtime()
        val feedback = instrumentation.uiAutomation.executeAndWaitForEvent({}, { event ->
            event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                event.packageName == context.packageName && event.text.any { it.toString() == expected }
        }, 37_000)
        feedback.recycle()
        val duration = SystemClock.elapsedRealtime() - start
        instrumentation.sendStatus(2, Bundle().apply { putLong("recording_timeout_ms", duration) })
        assertTrue(duration in 28_000L..35_000L)
    }

    private fun spaceCenter(button: View): Point {
        val origin = IntArray(2).also(button::getLocationOnScreen)
        return Point(origin[0] + button.width / 2, origin[1] + button.height / 2)
    }

    private fun tapEvent(position: Point, down: Long, action: Int) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, position.x.toFloat(), position.y.toFloat(), 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
        finally { event.recycle() }
    }

    private fun installPublicModel(entry: LocalModelEntry) {
        val architecture = when (checkNotNull(entry.chat)) {
            LocalChatTemplate.QWEN3 -> "qwen3"
            LocalChatTemplate.PHI_4_MINI -> "phi3"
        }
        val fixtures = context.noBackupFilesDir.resolve("local-model-cpu-probe")
        graph.localModels.store.install(entry.release, { fixtures.resolve(it.name).inputStream() },
            { GgufMetadata.verify(it, architecture) }, { false }, {})
    }

    private fun withQwen17(work: (LocalModelEntry) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicLocalModelUiId") == "qwen3-1-7b")
        withPublicModel(work = work)
    }

    private fun withSmallQwen(work: (LocalModelEntry) -> Unit) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue((arguments.getString("publicLocalModelUiId") ?: LocalModelCatalog.QWEN_06_ID) == LocalModelCatalog.QWEN_06_ID)
        withPublicModel(work = work)
    }

    private fun withPublicModel(allowDownloaded: Boolean = false, work: (LocalModelEntry) -> Unit) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("publicLocalModelUiProbe") == "true")
        val modelId = arguments.getString("publicLocalModelUiId") ?: "qwen3-0-6b"
        val entry = LocalModelCatalog.entries.single { it.release.id == modelId }
        check("Active default network: none" in shell("dumpsys connectivity")) { "Test requires offline emulator" }
        val config = graph.aiConfiguration.read()
        check(!config.enabled && !config.saveConversations && !config.hasActiveKey()) { "Use a disposable installation" }
        val priorKeyboard = graph.settings.keyboardModel.selection
        val priorAssistant = graph.settings.assistantModel.selection
        val priorLocal = graph.settings.localAiEnabled
        val priorIncognito = graph.settings.incognitoMode
        val priorLearning = graph.settings.learningEnabled
        val release = entry.release
        // Only read-only scenarios can reuse a settings download after going offline.
        val downloaded = arguments.getString("useDownloadedPublicModel") == "true"
        val installed = graph.localModels.store.installed(release.id)
        if (downloaded) {
            check(allowDownloaded && arguments.getString("publicLocalModelUiId") == release.id)
            check(installed?.fingerprint == release.fingerprint)
        } else check(installed == null)
        try {
            if (!downloaded) installPublicModel(entry)
            graph.localModels.refresh()
            onMain {
                graph.settings.clearLocalModelChoices()
                graph.settings.localAiEnabled = true
                graph.settings.incognitoMode = false
                graph.settings.learningEnabled = true
            }
            save(AiConfiguration(enabled = true))
            await(15_000) { graph.localModels.isInstalled(release.id) }
            work(entry)
        } finally {
            save(config)
            onMain {
                graph.settings.keyboardModel.selection = priorKeyboard
                graph.settings.assistantModel.selection = priorAssistant
                graph.settings.localAiEnabled = priorLocal
                graph.settings.incognitoMode = priorIncognito
                graph.settings.learningEnabled = priorLearning
            }
            if (!downloaded) graph.localModels.store.remove(release.id)
            graph.localModels.refresh()
        }
    }

    private fun selectLocalModel(name: String) {
        click(UiR.string.ai_switch_model)
        click(UiR.string.ai_local_mode)
        click(UiR.string.ai_local_choose_model)
        clickView("reviewed model menu item") { it is TextView && it.text == name }
    }

    private fun launchAssistant(): AiAssistantActivity {
        val monitor = instrumentation.addMonitor(AiAssistantActivity::class.java.name, null, false)
        try {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClass(context, AiAssistantLauncherActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launcher)
            return checkNotNull(monitor.waitForActivityWithTimeout(15_000) as? AiAssistantActivity)
        } finally { instrumentation.removeMonitor(monitor) }
    }

    private fun runAssistantPrompt(assistant: AiAssistantActivity, model: String, operation: String, text: String): String {
        val send = assistant.findViewById<View>(UiR.id.ai_assistant_send)
        val stop = assistant.findViewById<View>(UiR.id.ai_assistant_stop)
        await(15_000) { send.isEnabled && assistant.hasWindowFocus() }
        val started = SystemClock.elapsedRealtime()
        onMain {
            assistant.findViewById<EditText>(UiR.id.ai_assistant_prompt).setText(text)
            assertTrue(send.isEnabled && send.performClick())
            assertTrue("The offline request must start", stop.isEnabled)
        }
        await(RESPONSE_TIMEOUT_MILLIS) { !stop.isEnabled }
        recordResponseTime(model, operation, started)
        return onMain { assistant.findViewById<TextView>(UiR.id.ai_assistant_result).text.toString() }
    }

    private fun recordResponseTime(model: String, operation: String, started: Long) {
        instrumentation.sendStatus(0, Bundle().apply {
            putString("ui_model", model)
            putString("ui_operation", operation)
            putLong("ui_response_ms", SystemClock.elapsedRealtime() - started)
        })
    }

    private fun save(config: AiConfiguration) {
        val done = CountDownLatch(1)
        var saved = false
        graph.updateAiConfiguration(config) { saved = it; done.countDown() }
        assertTrue(done.await(15, TimeUnit.SECONDS) && saved)
    }

    private fun <T : android.app.Activity> instrumentActivity(type: Class<T>, ordinaryEditor: Boolean = false): T =
        checkNotNull(type.cast(instrumentation.startActivitySync(Intent(context, type).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("ordinary_fixture", ordinaryEditor))))

    private fun keyboardService(panel: ZeroInputView): dev.zeroinput.ime.ZeroInputService {
        var owner = panel.context
        while (owner is android.content.ContextWrapper && owner !is dev.zeroinput.ime.ZeroInputService) {
            owner = owner.baseContext
        }
        return owner as dev.zeroinput.ime.ZeroInputService
    }

    private fun keyboard() = views().filterIsInstance<ZeroInputView>().single()

    private fun click(label: Int) = clickView(context.resources.getResourceEntryName(label)) {
        it is TextView && it.text == it.context.getString(label)
    }

    private fun clickView(name: String, match: (View) -> Boolean) {
        fun find() = views().firstOrNull { it.isEnabled && match(it) }
        await(15_000) { find() != null }
        DeviceTouch.tap { checkNotNull(find()) { "Control disappeared before touch: $name" } }
    }

    private fun views(): Sequence<View> = WindowInspector.getGlobalWindowViews().asReversed().asSequence().flatMap(::walk)

    private fun walk(view: View): Sequence<View> = sequence {
        if (!view.isShown) return@sequence
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(walk(view.getChildAt(index)))
    }

    private fun await(timeoutMs: Long, predicate: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (!onMain(predicate)) {
            check(SystemClock.elapsedRealtime() < end) { "Timed out waiting for the offline model interface" }
            SystemClock.sleep(80)
        }
    }

    private fun <T> onMain(action: () -> T): T {
        var value: Result<T>? = null
        instrumentation.runOnMainSync { value = runCatching(action) }
        return checkNotNull(value).getOrThrow()
    }

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command),
    ).bufferedReader().use { it.readText() }

    private companion object {
        const val RESPONSE_TIMEOUT_MILLIS = 125_000L
    }
}
