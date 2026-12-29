package dev.zeroinput.ime.ai

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.google.android.material.checkbox.MaterialCheckBox
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PageDirection
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.core.InputCommand
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.input.LocalDraftInput
import dev.zeroinput.ime.testing.DeviceTouch
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.AiConfiguration
import dev.zeroinput.userdata.AiConversationRepository
import dev.zeroinput.userdata.AiProviderProfile
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class AiWorkbenchFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ready = InputSessionState(privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE))

    @Test fun allActionsStreamAndRequireExplicitInsertion() = withFixture { f ->
        for ((label, action) in listOf(UiR.string.ai_action_ask to AiAction.ASK, UiR.string.ai_action_plan to AiAction.PLAN,
            UiR.string.ai_action_polish to AiAction.POLISH, UiR.string.ai_action_rewrite to AiAction.REWRITE,
            UiR.string.ai_action_translate to AiAction.TRANSLATE)) {
            DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
            onMain { f.panel.renderAiDraft("public question", ready) }
            DeviceTouch.tap { f.button(label) }
            DeviceTouch.tap { f.button(UiR.string.ai_submit) }
            onMain {
                assertEquals(action, f.provider.request?.action)
                assertTrue(f.inserted.isEmpty())
                assertFalse(f.panel.findViewById<TextView>(UiR.id.ai_insert_result).isEnabled)
                f.provider.emit(AiStreamEvent.Delta("public "))
                f.provider.emit(AiStreamEvent.Completed("public answer"))
            }
            await { f.panel.findViewById<TextView>(UiR.id.ai_insert_result).isEnabled }
            onMain { assertTrue("Completion must not insert automatically", f.inserted.isEmpty()) }
            DeviceTouch.tap { f.panel.findViewById<TextView>(UiR.id.ai_insert_result) }
            onMain {
                assertEquals(listOf("public answer"), f.inserted)
                assertNull(f.controller.consumeResult { true })
                f.inserted.clear()
                assertFalse(f.panel.isAiOpen)
            }
        }
    }

    @Test fun rejectingConnectionKeepsAnswerForExplicitSecondTap() = withFixture { f ->
        DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
        onMain { f.panel.renderAiDraft("question", ready) }
        DeviceTouch.tap { f.button(UiR.string.ai_submit) }
        val literal = "    `<think>literal</think>`  \n"
        onMain { f.acceptsCommit = false; f.provider.emit(AiStreamEvent.Completed("<think>outer<think>inner</think>outer</think>$literal")) }
        await { f.panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled }
        DeviceTouch.tap { f.panel.findViewById<View>(UiR.id.ai_insert_result) }
        onMain { assertTrue(f.panel.isAiOpen); assertTrue(f.inserted.isEmpty()); f.acceptsCommit = true }
        DeviceTouch.tap { f.panel.findViewById<View>(UiR.id.ai_insert_result) }
        onMain { assertEquals(listOf(literal), f.inserted); assertFalse(f.panel.isAiOpen) }
    }

    @Test fun reopeningThePanelDuringInsertionKeepsTheNewDraftAndSuppressesOldFeedback() = withFixture { f ->
        for (accepted in listOf(true, false)) {
            DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
            onMain { f.panel.renderAiDraft("question", ready) }
            DeviceTouch.tap { f.button(UiR.string.ai_submit) }
            onMain {
                f.acceptsCommit = accepted
                f.duringWrite = {
                    f.panel.returnToKeyboard()
                    assertTrue(f.labelled(UiR.string.ai_open).performClick())
                    f.panel.renderAiDraft("new draft", ready)
                }
                f.provider.emit(AiStreamEvent.Completed("public answer"))
            }
            await { f.panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled }
            DeviceTouch.tap { f.panel.findViewById<View>(UiR.id.ai_insert_result) }
            onMain {
                assertTrue(f.panel.isAiOpen)
                assertTrue(visible(f.panel).filterIsInstance<TextView>().any { it.text.toString() == "new draft" })
                assertFalse(f.panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled)
                assertEquals(0, f.warnings)
                assertEquals(if (accepted) 1 else 0, f.inserted.size)
                f.inserted.clear()
                f.panel.returnToKeyboard()
            }
        }
    }

    @Test fun editorThatWritesWithoutAcknowledgingIsNotReplayedWhenUserLeaves() = withFixture { f ->
        DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
        onMain { f.panel.renderAiDraft("question", ready) }
        DeviceTouch.tap { f.button(UiR.string.ai_submit) }
        onMain {
            f.acceptsCommit = false
            f.writesBeforeRejecting = true
            f.provider.emit(AiStreamEvent.Completed("public answer"))
        }
        await { f.panel.findViewById<View>(UiR.id.ai_insert_result).isEnabled }
        DeviceTouch.tap { f.panel.findViewById<View>(UiR.id.ai_insert_result) }
        onMain {
            assertTrue(f.panel.isAiOpen)
            f.panel.returnToKeyboard()
            assertNull(f.controller.consumeResult { error("stale editor commit") })
            assertEquals(listOf("public answer"), f.inserted)
        }
    }

    @Test fun stoppedAndPrivacyRevokedResponsesNeverBecomeInsertable() = withFixture { f ->
        DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
        onMain { f.panel.renderAiDraft("public question", ready) }
        DeviceTouch.tap { f.button(UiR.string.ai_submit) }
        val cancelled = onMain { checkNotNull(f.provider.listener) }
        DeviceTouch.tap { f.button(UiR.string.ai_cancel) }
        onMain { cancelled(AiStreamEvent.Completed("late public response")) }
        instrumentation.waitForIdleSync()
        onMain { assertFalse(f.panel.findViewById<TextView>(UiR.id.ai_insert_result).isEnabled); assertNull(f.controller.consumeResult { true }) }
        DeviceTouch.tap { f.button(UiR.string.ai_submit) }
        val oldEditor = onMain { checkNotNull(f.provider.listener) }
        onMain {
            f.allowed = false
            f.panel.renderSession(InputSessionState(privacy = SessionPrivacy(false, true, false, PrivacyReason.INCOGNITO_MODE)))
            oldEditor(AiStreamEvent.Completed("obsolete public response"))
        }
        instrumentation.waitForIdleSync()
        onMain { assertFalse(f.panel.isAiOpen); assertNull(f.controller.consumeResult { true }); assertTrue(f.inserted.isEmpty()) }
    }

    @Test fun multipleResponseSectionsCanBeSelectedBeforeInsertion() = withFixture { f ->
        DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
        onMain { f.panel.renderAiDraft("public question", ready) }
        DeviceTouch.tap { f.button(UiR.string.ai_submit) }
        onMain { f.provider.emit(AiStreamEvent.Completed("first section\n\nsecond section\n\nthird section")) }
        await { f.panel.findViewById<View>(UiR.id.ai_result_sections_toggle).isShown }
        onMain { f.panel.findViewById<View>(UiR.id.ai_result_sections_toggle).performClick() }
        await { visible(f.panel).filterIsInstance<MaterialCheckBox>().size == 4 }
        onMain {
            val sections = visible(f.panel).filterIsInstance<MaterialCheckBox>()
            assertEquals("Select-all plus three answer sections", 4, sections.size)
            assertFalse(f.panel.findViewById<TextView>(UiR.id.ai_insert_result).isEnabled)
            sections[2].performClick()
            sections[3].performClick()
            assertTrue(f.panel.findViewById<TextView>(UiR.id.ai_insert_result).isEnabled)
            f.panel.findViewById<TextView>(UiR.id.ai_insert_result).performClick()
            assertEquals(listOf("second section\n\nthird section"), f.inserted)
        }
    }

    @Test fun aiCandidatesStayInTheDraftAndUseTheirOwnSelectionRoute() = withFixture { f ->
        val aiSelections = mutableListOf<String>()
        val hostSelections = mutableListOf<String>()
        onMain {
            f.panel.onAiCandidateSelected = { _, id -> aiSelections += id }
            f.panel.onCandidateSelected = { _, id -> hostSelections += id }
        }
        DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
        fun render(input: String) = f.panel.renderAiDraft("public question", ready.copy(snapshot = EngineSnapshot(
            rawInput = input, candidates = listOf(Candidate("ai-candidate", "你")), hasNextPage = true,
        )))
        onMain { render("n") }
        val candidate = onMain {
            visible(f.panel).filterIsInstance<TextView>().single {
                it.contentDescription == f.panel.context.getString(UiR.string.candidate_description, "你")
            }
        }
        onMain {
            val start = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 5f, 5f, 0)
                try { candidate.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN)
            render("ni")
            touch(MotionEvent.ACTION_UP)
            assertTrue(aiSelections.isEmpty())
            touch(MotionEvent.ACTION_DOWN)
            f.panel.cancelPendingGestures()
            touch(MotionEvent.ACTION_UP)
            assertTrue(aiSelections.isEmpty())
        }
        DeviceTouch.tap { candidate }
        onMain {
            assertEquals(listOf("ai-candidate"), aiSelections)
            assertTrue(hostSelections.isEmpty())
        }
    }

    @Test fun cancelledDraftPagingDoesNotReachEitherControllerAndFreshPagingStaysLocal() = withFixture { f ->
        val draft = mutableListOf<PageDirection>()
        val host = mutableListOf<PageDirection>()
        DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
        onMain {
            f.panel.onAiCandidatePageChanged = { draft += it }
            f.panel.onCandidatePageChanged = { host += it }
            f.panel.renderAiDraft("", ready.copy(snapshot = EngineSnapshot(
                rawInput = "ni", candidates = listOf(Candidate("fixture", "你")), hasPreviousPage = true,
            )))
        }
        instrumentation.waitForIdleSync()
        fun previousPage() {
            val description = f.panel.context.getString(UiR.string.candidate_description, "你")
            val strip = visible(f.panel).filterIsInstance<HorizontalScrollView>().single { view ->
                visible(view).any { it.contentDescription == description }
            }
            assertTrue(strip.performAccessibilityAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD.id, null))
        }
        onMain {
            previousPage()
            f.panel.cancelPendingGestures()
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertTrue(draft.isEmpty())
            previousPage()
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(listOf(PageDirection.PREVIOUS), draft)
            assertTrue(host.isEmpty())
        }
    }

    @Test fun taskLongDeleteClearsOnlyThePreeditThenAnIdleDeleteRemovesOneCharacter() = withDrafts {
        panel.dispatchKeyboardAction(KeyboardAction.LiteralText("keep"))
        for (letter in "ni") panel.dispatchKeyboardAction(KeyboardAction.Text(letter.toString()))
        assertTrue(taskState.snapshot.isComposing)
        val backspace = fixture.labelled(UiR.string.key_backspace)
        assertTrue(backspace.performLongClick())
        assertFalse(taskState.snapshot.isComposing)
        assertEquals("keep", task.committedText())
        assertTrue(backspace.performLongClick())
        assertEquals("kee", task.committedText())
        assertEquals(0, chatStops)
        assertEquals("chat", chat.committedText())
    }

    @Test fun taskCandidatesAndCommandsRespectRevocationAndStayOutOfChat() = withDrafts {
        assertTrue(task.appendPreedit("hao"))
        val candidate = taskState.snapshot.candidates.first()
        allowed = false
        panel.onAiCandidateSelected(0, candidate.id)
        assertTrue(panel.onClearCompositionRequested())
        assertTrue(taskState.snapshot.isComposing)
        assertEquals("", task.committedText())
        allowed = true
        panel.onAiCandidateSelected(0, candidate.id)
        assertEquals(candidate.text, task.committedText())
        binding.command(panel, InputCommand.Backspace)
        assertEquals("", task.committedText())
        panel.onAiDraftChanged(KeyboardAction.LiteralText("stale"))
        assertEquals("chat", chat.committedText())
        assertEquals(0, chatStops)
        assertTrue(fixture.inserted.isEmpty())
    }

    @Test fun tapRetiredDuringPrivacyRefreshDoesNotStopChatOrInvalidateTheNextTap() = withDrafts {
        task.close()
        panel.setAiDeviceAgentMode(false)
        panel.findViewById<TextView>(UiR.id.ai_draft_text).performClick()
        assertTrue(panel.isAiEditing)
        val tap = KeyboardAction.MoveDraftCaret(1, chatCaretRevision)
        duringSync = { chat.refreshDisplay() }
        panel.dispatchKeyboardAction(tap)
        assertEquals(0, chatStops)
        duringSync = {}
        val current = KeyboardAction.MoveDraftCaret(1, chatCaretRevision)
        panel.dispatchKeyboardAction(tap)
        assertEquals(0, chatStops)
        panel.dispatchKeyboardAction(current)
        assertEquals(1, chatStops)
        panel.dispatchKeyboardAction(KeyboardAction.LiteralText("!"))
        assertEquals("c!hat", chat.committedText())
    }

    @Test fun replacingTheDraftDuringPrivacyOrStopCallbacksDiscardsTheOriginalAction() = withDrafts {
        duringSync = {
            task.start(InputLanguage.CHINESE)
            assertTrue(task.replaceCommittedText("new"))
        }
        panel.dispatchKeyboardAction(KeyboardAction.LiteralText("old"))
        assertEquals("new", task.committedText())
        assertTrue(panel.onClearCompositionRequested())
        duringSync = {}
        task.close()
        panel.setAiDeviceAgentMode(false)
        panel.findViewById<TextView>(UiR.id.ai_draft_text).performClick()
        assertTrue(panel.isAiEditing)
        duringStop = {
            chat.start(InputLanguage.CHINESE)
            chat.replaceCommittedText("replacement")
        }
        panel.dispatchKeyboardAction(KeyboardAction.Backspace)
        assertEquals(1, chatStops)
        assertEquals("replacement", chat.committedText())
        panel.renderAiDeviceAgentDraft("stale", ready)
        assertEquals("replacement", panel.findViewById<TextView>(UiR.id.ai_draft_text).text.toString())
    }

    private fun withDrafts(test: Drafts.() -> Unit) = withFixture { fixture ->
        DeviceTouch.tap { fixture.labelled(UiR.string.ai_open) }
        onMain { Drafts(fixture).use { it.test() } }
    }

    private inner class Drafts(val fixture: Fixture) : AutoCloseable {
        val panel = fixture.panel
        private val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        var allowed = true
        var chatStops = 0
        var duringSync: () -> Unit = {}
        var duringStop: () -> Unit = {}
        var taskState = InputSessionState()
        var chatCaretRevision = 0L
        val chat = LocalDraftInput({ graph }, { false }, {}, { text, code, state ->
            panel.renderAiDraft(text, state, code)
        }, maxChars = 64, renderCaret = { chatCaretRevision = it.revision })
        val task = LocalDraftInput({ graph }, { false }, {}, { text, code, state ->
            taskState = state
            panel.renderAiDeviceAgentDraft(text, state, code)
        }, maxChars = 64)
        val binding = AiDraftInputBinding(chat, task, { duringSync() }, { allowed && it === panel },
            { chatStops++; duringStop() })

        init {
            binding.bind(panel)
            panel.onClearCompositionRequested = { binding.clearComposition(panel) }
            chat.start(InputLanguage.CHINESE)
            chat.replaceCommittedText("chat")
            panel.setAiDeviceAgentMode(true)
            task.start(InputLanguage.CHINESE)
        }

        override fun close() { task.close(); chat.close() }
    }

    @Test fun switchingToTaskEditingCancelsKeysAlreadyHeldInChat() = withFixture { f ->
        DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
        onMain {
            val keyboard = visible(f.panel).filterIsInstance<KeyboardPanel>().single()
            val key = visible(keyboard).filterIsInstance<TextView>().first { it.text.toString() == "q" }
            var chat = 0
            var task = 0
            f.panel.onAiDraftChanged = { chat++ }
            f.panel.onAiDeviceAgentDraftChanged = { task++ }
            val start = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, 5f, 5f, 0)
                try { key.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN)
            f.panel.setAiDeviceAgentMode(true)
            touch(MotionEvent.ACTION_UP)
            assertEquals(0, task)
            touch(MotionEvent.ACTION_DOWN)
            touch(MotionEvent.ACTION_UP)
            assertEquals(1, task)
            assertEquals(0, chat)
        }
    }

    @Test fun taskCandidatesRefreshAndReturnToTypingWhenCompositionEnds() = withFixture { f ->
        DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
        fun render(id: String) = f.panel.renderAiDeviceAgentDraft("", ready.copy(snapshot = EngineSnapshot(
            rawInput = "ni", candidates = listOf(Candidate(id, id)),
        )))
        fun shows(label: String) = visible(f.panel).filterIsInstance<TextView>().any { it.text.toString() == label }
        onMain {
            f.panel.setAiDeviceAgentMode(true)
            render("first")
            f.labelled(UiR.string.expand_candidates).performClick()
        }
        await { shows("first") && visible(f.panel).none { it is KeyboardPanel } }
        onMain { render("second") }
        await { shows("second") && !shows("first") }
        onMain { f.panel.renderAiDeviceAgentDraft("done", ready) }
        await { visible(f.panel).any { it is KeyboardPanel } && !shows("second") }
        onMain { assertTrue(f.inserted.isEmpty()) }
    }

    @Test fun rejectedAiOpeningDoesNotReshowThePanelOrLoadConversations() = withFixture { f ->
        onMain {
            var loads = 0
            f.panel.onAiConversationsRequested = { loads++ }
            f.panel.onAiVisibilityChanged = { if (it) f.panel.returnToKeyboard() }
            assertTrue(f.labelled(UiR.string.ai_open).performClick())
            assertFalse(f.panel.isAiOpen)
            assertEquals(0, loads)
            assertFalse(f.panel.findViewById<TextView>(UiR.id.ai_draft_text).isShown)
            assertTrue(visible(f.panel).any { it is KeyboardPanel })
        }
    }

    @Test fun conversationTranscriptStartsCollapsedAndCanBeOpened() = withFixture { f ->
        DeviceTouch.tap { f.labelled(UiR.string.ai_open) }
        onMain {
            val conversation = AiConversation(id = "fixture", title = "Public fixture", messages = listOf(
                AiMessage(AiRole.USER, "earlier question"),
                AiMessage(AiRole.ASSISTANT, "earlier answer"),
                AiMessage(AiRole.USER, "current question"),
                AiMessage(AiRole.ASSISTANT, "current answer"),
            ))
            f.panel.renderAiHistoryStatus(saving = true, loading = false, failed = false)
            f.panel.renderAiConversations(listOf(AiConversationSummary(conversation.id, conversation.title, 0)))
            f.panel.onAiConversationSelected = { it == conversation.id }
            f.button(UiR.string.ai_conversations_title).performClick()
            visible(f.panel).filterIsInstance<TextView>().single { it.text == "Public fixture" }.performClick()
            f.panel.renderAiConversation(conversation)
            assertTrue(visible(f.panel).none { it is TextView && it.text.toString().contains("earlier question") })
            f.button(UiR.string.ai_show_history).performClick()
            assertTrue(visible(f.panel).any { it is TextView && it.text.toString().contains("earlier question") })
            f.button(UiR.string.ai_hide_history).performClick()
            assertTrue(visible(f.panel).none { it is TextView && it.text.toString().contains("earlier question") })
        }
    }

    private fun withFixture(test: (Fixture) -> Unit) {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        val fixture = onMain { Fixture(activity) }
        try { test(fixture) } finally { onMain { fixture.close(); activity.finish() } }
    }

    private inner class Fixture(activity: KeyboardPreviewFixtureActivity) : AutoCloseable {
        val panel = activity.keyboard
        val provider = PublicProvider()
        val inserted = mutableListOf<String>()
        var acceptsCommit = true
        var writesBeforeRejecting = false
        var warnings = 0
        var duringWrite: () -> Unit = {}
        private val connection = object : android.view.inputmethod.BaseInputConnection(panel, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if (acceptsCommit || writesBeforeRejecting) inserted += text.toString()
                duringWrite()
                return acceptsCommit
            }
        }
        var allowed = true
        private val profile = AiProviderProfile(
            id = "fixture",
            name = "Fixture",
            endpoint = "https://provider.example/v1/chat/completions",
            apiKey = "public-fixture",
            models = listOf("fixture-model"),
            selectedModel = "fixture-model",
        )
        private val worker = Executors.newSingleThreadExecutor()
        private val handler = Handler(Looper.getMainLooper())
        val controller = AiWorkbenchController(AiCoordinator(provider), AiConversationRepository(PublicMemoryStore()), worker,
            {
                AiConfiguration(
                    enabled = true,
                    networkAllowed = true,
                    providers = listOf(profile),
                    selectedProviderId = profile.id,
                )
            }, AiDataGeneration(),
            { handler.post(it) }, { allowed && panel.isAiOpen }, panel::renderAi,
            panel::renderAiConversations, panel::renderAiConversation,
            generationPolicy = { config -> AiEditorPolicy.generationPolicy(config.enabled, config.networkAllowed, ready.privacy) })

        init {
            panel.renderSession(ready)
            panel.onAiSubmit = controller::submit
            panel.onAiCancel = controller::stop
            panel.onAiInsert = { displayed, thinking, sections ->
                val inserted = controller.consumeResult(thinking, displayed, sections, onUnconfirmed = { warnings++ }) {
                    connection.commitText(it, 1)
                }
                if (inserted != null) panel.returnToKeyboard()
            }
            panel.onAiVisibilityChanged = { if (!it) controller.invalidate() }
        }
        fun button(label: Int, vararg args: Any) = visible(panel).filterIsInstance<TextView>().first {
            it.text == it.context.getString(label, *args)
        }
        fun labelled(label: Int) = visible(panel).first { it.contentDescription == it.context.getString(label) }
        override fun close() { controller.invalidate(); worker.shutdownNow(); panel.release() }
    }

    private class PublicProvider : AiProvider {
        var request: AiRequest? = null
        var listener: ((AiStreamEvent) -> Unit)? = null
        override fun stream(request: AiRequest, listener: (AiStreamEvent) -> Unit): AiRequestHandle {
            this.request = request
            this.listener = listener
            return object : AiRequestHandle { override fun cancel() = Unit }
        }
        fun emit(event: AiStreamEvent) { listener?.invoke(event) }
    }
    private class PublicMemoryStore : EncryptedStore {
        override fun read(): ByteArray? = null
        override fun write(plaintext: ByteArray) { error("History saving must remain disabled in this fixture") }
        override fun delete(deleteKey: Boolean) = Unit
    }
    private fun visible(root: View): List<View> = if (!root.isShown) emptyList() else
        listOf(root) + if (root is ViewGroup) (0 until root.childCount).flatMap { visible(root.getChildAt(it)) } else emptyList()
    private fun hasButton(root: View, label: Int): Boolean = visible(root).filterIsInstance<TextView>().any {
        it.text == it.context.getString(label)
    }
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(50)
        }
        fail("Public AI fixture did not reach the expected state")
    }
    private fun <T> onMain(action: () -> T): T {
        var value: Result<T>? = null
        instrumentation.runOnMainSync { value = runCatching(action) }
        return checkNotNull(value).getOrThrow()
    }
}
