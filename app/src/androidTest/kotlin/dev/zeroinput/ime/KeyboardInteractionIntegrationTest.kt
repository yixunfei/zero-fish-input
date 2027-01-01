package dev.zeroinput.ime

import android.content.ContextWrapper
import android.content.Intent
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodSubtype
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport
import dev.zeroinput.ime.testing.AiImeFixtureConfiguration
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.testing.languagePackArchive
import dev.zeroinput.ime.ui.CandidateStripView
import dev.zeroinput.ime.ui.InputEngineStatus
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

internal fun ZeroInputView.imeService(): ZeroInputService {
    var current = context
    while (current is ContextWrapper && current !is ZeroInputService) current = current.baseContext
    return current as ZeroInputService
}

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class KeyboardInteractionIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private enum class Interruption { REJECT, RESTART, UNKNOWN }

    @Suppress("DEPRECATION") // Bind an editor that interrupts the IME synchronously during commitText.
    @Test fun interruptedHandwritingOnlyKeepsAnExplicitlyRefusedCharacterForRetry() = withEditor(ordinary = true) {
        instrumentation.waitForIdleSync()
        onMain {
            val panel = checkNotNull(panelOrNull())
            val service = panel.imeService()
            val ime = service.onCreateInputMethodInterface()
            val original = checkNotNull(service.currentInputConnection)
            val info = checkNotNull(service.currentInputEditorInfo)
            var attempts = 0
            val editor = object : InputConnectionWrapper(original, false) {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    assertTrue("Unexpected follow-up edit", text.toString() == "十")
                    attempts++
                    panel.cancelPendingInputEvents()
                    if (attempts == 3) error("Uncertain delivery")
                    return attempts != 1
                }
            }
            try {
                ime.restartInput(editor, info)
                assertSame(editor, service.currentInputConnection)
                fun button(label: Int) = views(panel).first { it.contentDescription == panel.context.getString(label) }
                button(UiR.string.handwriting_open).performClick()
                assertTrue(panel.isHandwritingOpen)
                val canvas = button(UiR.string.handwriting_canvas)
                canvas.layout(0, 0, 400, 200)
                fun write() {
                    val now = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(now, now, action, 80f, 60f, 0)
                        try { assertTrue(canvas.dispatchTouchEvent(event)) } finally { event.recycle() }
                    }
                    panel.renderHandwritingCandidates(listOf("十"))
                }
                write()
                button(UiR.string.handwriting_enter).performClick()
                assertEquals(1, attempts)
                assertTrue("An explicit refusal lost the character", panel.containsHandwritingCandidate("十"))
                button(UiR.string.handwriting_space).performClick()
                assertEquals(2, attempts)
                assertFalse(panel.containsHandwritingCandidate("十"))
                write()
                button(UiR.string.handwriting_enter).performClick()
                assertEquals(3, attempts)
                assertFalse(panel.containsHandwritingCandidate("十"))
            } finally { ime.restartInput(original, info) }
        }
    }

    @Test fun reopeningTheKeyboardDoesNotReplayTheEditorsOriginalSentenceHint() = withEnglishEditor { service, info, _ ->
        service.onFinishInputView(false)
        service.onStartInputView(info, false)
        assertEquals("Reopening must wait for the current cursor hint", "i", letterI().text.toString())
    }

    @Test fun hardwareLetterConsumesSentenceHintBeforeEditorAcknowledgesComposition() = withEnglishEditor { service, _, preedit ->
        val panel = checkNotNull(panelOrNull())
        panel.applySentenceCase(true)
        assertEquals("I", letterI().text.toString())
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_H)
        assertTrue(service.onKeyDown(down.keyCode, down))
        assertTrue(service.onKeyUp(down.keyCode, KeyEvent.changeAction(down, KeyEvent.ACTION_UP)))
        assertTrue(preedit() == "h")
        letterI().performClick()
        assertTrue("A stale hint changed the second letter", preedit() == "hi")
    }

    @Test fun interruptedHardwarePressCannotResumeEditingTheSameComposition() = withEnglishEditor { service, _, preedit ->
        val panel = checkNotNull(panelOrNull())
        val code = KeyEvent.KEYCODE_H
        val start = SystemClock.uptimeMillis()
        val held = KeyEvent(start, start, KeyEvent.ACTION_DOWN, code, 0)
        assertTrue(service.onKeyDown(code, held))
        assertTrue(service.onKeyDown(code, KeyEvent.changeTimeRepeat(held, start + 100, 1)))
        assertTrue(preedit() == "hh")
        panel.cancelPendingInputEvents()
        assertTrue(service.onKeyDown(code, KeyEvent.changeTimeRepeat(held, start + 200, 2)))
        assertTrue(service.onKeyUp(code, KeyEvent.changeAction(held, KeyEvent.ACTION_UP)))
        assertTrue("A cancelled press continued typing", preedit() == "hh")
        val fresh = KeyEvent(start + 300, start + 300, KeyEvent.ACTION_DOWN, code, 0)
        assertTrue(service.onKeyDown(code, fresh))
        assertTrue(service.onKeyUp(code, KeyEvent.changeAction(fresh, KeyEvent.ACTION_UP)))
        assertTrue("The next press should edit normally", preedit() == "hhh")
    }

    private fun letterI() = views(checkNotNull(panelOrNull())).filterIsInstance<KeyboardPanel>()
        .single { it.isShown }.let(::views).filterIsInstance<TextView>()
        .single { it.isShown && it.text.toString().equals("i", ignoreCase = true) }

    @Suppress("DEPRECATION")
    private fun withEnglishEditor(action: (ZeroInputService, EditorInfo, () -> String) -> Unit) =
        withEditor(ordinary = true) {
            instrumentation.waitForIdleSync()
            onMain {
                val panel = checkNotNull(panelOrNull())
                val service = panel.imeService()
                val ime = service.onCreateInputMethodInterface()
                val original = checkNotNull(service.currentInputConnection)
                val info = checkNotNull(service.currentInputEditorInfo)
                val originalCaps = info.initialCapsMode
                var preedit = ""
                val editor = object : InputConnectionWrapper(original, false) {
                    override fun getCursorCapsMode(reqModes: Int) = 0
                    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                        preedit = text.toString()
                        return true
                    }
                }
                try {
                    info.initialCapsMode = TextUtils.CAP_MODE_SENTENCES
                    ime.restartInput(editor, info)
                    ime.changeInputMethodSubtype(InputMethodSubtype.InputMethodSubtypeBuilder()
                        .setLanguageTag("en-US").setSubtypeMode("keyboard").build())
                    assertTrue(panel.acceptsSentenceCase)
                    action(service, info) { preedit }
                } finally {
                    info.initialCapsMode = originalCaps
                    ime.restartInput(original, info)
                }
            }
        }

    @Test fun restartDuringOldSessionCloseKeepsTheNewCompositionOnAReusedConnection() =
        checkRestartDuringCleanup(finish = false)

    @Test fun restartDuringFinishKeepsTheNewEditorAndItsComposition() =
        checkRestartDuringCleanup(finish = true)

    @Suppress("DEPRECATION")
    private fun checkRestartDuringCleanup(finish: Boolean) = withEditor(ordinary = true) {
        instrumentation.waitForIdleSync()
        onMain {
            val panel = checkNotNull(panelOrNull())
            val service = panel.imeService()
            val ime = service.onCreateInputMethodInterface()
            val original = checkNotNull(service.currentInputConnection)
            val info = checkNotNull(service.currentInputEditorInfo)
            var restarted = false
            var preedit = ""
            var finishes = 0
            val editor = object : InputConnectionWrapper(original, false) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    preedit = text.toString()
                    if (preedit.isEmpty() && !restarted) {
                        restarted = true
                        val next = if (finish) InputConnectionWrapper(this, false) else this
                        ime.restartInput(next, info)
                        panel.onKeyboardAction(KeyboardAction.Text("q"))
                    }
                    return true
                }
                override fun finishComposingText(): Boolean {
                    if (restarted) finishes++
                    return true
                }
            }
            try {
                ime.restartInput(editor, info)
                panel.onKeyboardAction(KeyboardAction.Text("n"))
                assertTrue(preedit == "n")
                if (finish) service.onFinishInput() else ime.restartInput(editor, info)
                assertTrue(restarted && preedit == "q")
                assertTrue("The closed controller cleared the new candidate strip", views(panel)
                    .filterIsInstance<TextView>().any {
                        it.javaClass.simpleName == "CompositionEditorView" && it.text.toString() == "q"
                    })
                panel.onKeyboardAction(KeyboardAction.Text("u"))
                assertTrue("The previous cleanup displaced the new composition", preedit == "qu")
                assertEquals(0, finishes)
            } finally {
                ime.restartInput(original, info)
            }
        }
    }

    @Test fun systemLanguageSwitchHonorsPrivacyBeforeQueuedSettingsRefresh() =
        checkPrivacyTransition { _, switchSubtype -> switchSubtype() }

    @Test fun disablingLearningBeforeSystemLanguageSwitchClearsTheOldPreedit() =
        checkPrivacyTransition(disableLearning = true) { _, switchSubtype -> switchSubtype() }

    @Test fun privacyCleanupRestartSupersedesTheSystemLanguageSwitch() =
        checkPrivacyTransition(restart = true) { _, switchSubtype -> switchSubtype() }

    @Test fun privacyCleanupRestartSupersedesTheKeyboardLanguageSwitch() =
        checkPrivacyTransition(restart = true) { panel, _ -> panel.onKeyboardAction(KeyboardAction.SwitchLanguage) }

    @Test fun privacyCleanupRestartProtectsNewCompositionFromOldClear() =
        checkPrivacyTransition(restart = true) { panel, _ -> assertTrue(panel.onClearCompositionRequested()) }

    @Suppress("DEPRECATION")
    private fun checkPrivacyTransition(
        disableLearning: Boolean = false,
        restart: Boolean = false,
        action: (ZeroInputView, () -> Unit) -> Unit,
    ) = withEditor(ordinary = true) { activity ->
        val settings = (activity.application as ZeroInputApplication).graph.settings
        instrumentation.waitForIdleSync()
        onMain {
            val panel = checkNotNull(panelOrNull())
            val service = panel.imeService()
            val ime = service.onCreateInputMethodInterface()
            val original = checkNotNull(service.currentInputConnection)
            val info = checkNotNull(service.currentInputEditorInfo)
            val incognito = settings.incognitoMode
            var preedit = ""
            var clears = 0
            var writes = 0
            val editor = object : InputConnectionWrapper(original, false) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    preedit = text.toString()
                    if (preedit.isEmpty() && ++clears == 1 && restart) {
                        // Android can reuse the connection when restarting the same field.
                        ime.restartInput(this, info)
                        panel.onKeyboardAction(KeyboardAction.Text("q"))
                    }
                    return true
                }
                override fun finishComposingText() = true
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    writes++
                    return true
                }
            }
            try {
                settings.incognitoMode = false
                ime.restartInput(editor, info)
                val before = settings.lastLanguage
                val target = if (before == InputLanguage.CHINESE) InputLanguage.ENGLISH else InputLanguage.CHINESE
                val subtype = InputMethodSubtype.InputMethodSubtypeBuilder()
                    .setLanguageTag(if (target == InputLanguage.ENGLISH) "en-US" else "zh-CN")
                    .setSubtypeMode("keyboard").build()
                panel.onKeyboardAction(KeyboardAction.Text("n"))
                assertTrue(preedit == "n")
                // Deliver the action before the posted settings refresh can run.
                if (disableLearning) settings.learningEnabled = false else settings.incognitoMode = true
                action(panel) { ime.changeInputMethodSubtype(subtype) }
                assertEquals(0, writes)
                assertEquals(1, clears)
                assertTrue(preedit == if (restart) "q" else "")
                assertEquals(if (restart) before else target, settings.lastLanguage)
            } finally {
                settings.incognitoMode = incognito
                ime.restartInput(original, info)
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test fun repeatedSubtypeKeepsThePrivateDraftAndPreeditUntilALanguageChange() = withEditor(ordinary = true) { activity ->
        val settings = (activity.application as ZeroInputApplication).graph.settings
        val wasEnabled = settings.privateDraftEnabled
        val vault = settings.secureClipboardEnabled
        fun toggle(enabled: Boolean) = settings.setPrivateDraftEnabled(enabled,
            dev.zeroinput.security.AuthenticationGrant.afterSuccessfulSystemAuthentication())
        fun subtype(tag: String) = InputMethodSubtype.InputMethodSubtypeBuilder()
            .setLanguageTag(tag).setSubtypeMode("keyboard").build()
        val chinese = subtype("zh-CN")
        val ime = onMain { checkNotNull(panelOrNull()).imeService().onCreateInputMethodInterface() }
        fun visible(text: String) = views(checkNotNull(panelOrNull())).filterIsInstance<TextView>()
            .any { it.isShown && it.text.toString() == text }
        try {
            onMain {
                if (!wasEnabled) assertTrue(toggle(true))
                ime.changeInputMethodSubtype(chinese)
            }
            instrumentation.waitForIdleSync()
            await { panelOrNull()?.isPrivateDraftOpen == true }
            onMain {
                val panel = checkNotNull(panelOrNull())
                panel.onKeyboardAction(KeyboardAction.LiteralText("abc"))
                panel.onKeyboardAction(KeyboardAction.Text("n"))
                panel.onKeyboardAction(KeyboardAction.Text("i"))
            }
            await { visible("•••") && visible("你") }
            onMain {
                ime.changeInputMethodSubtype(chinese)
                assertTrue(visible("•••") && visible("你"))
                ime.changeInputMethodSubtype(subtype("en-US"))
                assertFalse(visible("•••") || visible("你"))
                assertTrue(activity.editor.text.isEmpty())
            }
        } finally {
            onMain {
                if (!wasEnabled) toggle(false)
                settings.secureClipboardEnabled = vault
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test fun repeatedSubtypeDuringPreeditKeepsBackspaceWorkingInChineseAndEnglish() = withEditor { activity ->
        instrumentation.waitForIdleSync()
        onMain {
            val panel = checkNotNull(panelOrNull())
            val service = panel.imeService()
            val ime = service.onCreateInputMethodInterface()
            val original = checkNotNull(service.currentInputConnection)
            val info = checkNotNull(service.currentInputEditorInfo)
            try {
                for (tag in listOf("zh-CN", "en-US")) {
                    val subtype = InputMethodSubtype.InputMethodSubtypeBuilder()
                        .setLanguageTag(tag).setSubtypeMode("keyboard").build()
                    var preedit = ""
                    var cleared = 0
                    val editor = object : InputConnectionWrapper(original, false) {
                        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                            preedit = text.toString()
                            if (preedit.isEmpty()) cleared++ else ime.changeInputMethodSubtype(subtype)
                            return true
                        }
                        override fun finishComposingText() = true
                    }
                    ime.restartInput(editor, info)
                    ime.changeInputMethodSubtype(subtype)
                    val language = if (tag == "zh-CN") InputLanguage.CHINESE else InputLanguage.ENGLISH
                    assertEquals(language, (activity.application as ZeroInputApplication).graph.settings.lastLanguage)
                    panel.onKeyboardAction(KeyboardAction.Text("n"))
                    assertTrue(preedit == "n")
                    panel.onKeyboardAction(KeyboardAction.Backspace)
                    assertEquals(tag, 1, cleared)
                    assertTrue(preedit.isEmpty())
                }
                assertTrue(activity.editor.text.isEmpty())
            } finally { ime.restartInput(original, info) }
        }
    }

    @Test fun rejectedSubtypeSwitchKeepsOriginalLanguageAndEditablePreedit() =
        checkInterruptedSubtypeSwitch(Interruption.REJECT)

    @Test fun subtypeSwitchCannotOverwriteLanguageAfterSynchronousRestart() =
        checkInterruptedSubtypeSwitch(Interruption.RESTART)

    @Test fun repeatedSubtypeCallbackCannotReplayUncertainCommitOrSaveTargetLanguage() =
        checkInterruptedSubtypeSwitch(Interruption.UNKNOWN)

    @Test fun subtypeCallbackDuringRejectedWriteCannotSubmitTheSamePreeditTwice() =
        checkInterruptedSubtypeSwitch(Interruption.REJECT, repeatDuringWrite = true)

    @Test fun subtypeCallbackBeforeLostReplyCannotReplayOrPersistTargetLanguage() =
        checkInterruptedSubtypeSwitch(Interruption.UNKNOWN, repeatDuringWrite = true)

    @Suppress("DEPRECATION") // Deliver system callbacks synchronously to the running IME.
    private fun checkInterruptedSubtypeSwitch(interruption: Interruption, repeatDuringWrite: Boolean = false) = withEditor { activity ->
        val settings = (activity.application as ZeroInputApplication).graph.settings
        instrumentation.waitForIdleSync()
        onMain {
            val panel = checkNotNull(panelOrNull())
            val service = panel.imeService()
            val ime = service.onCreateInputMethodInterface()
            val original = checkNotNull(service.currentInputConnection)
            val info = checkNotNull(service.currentInputEditorInfo)
            var preedit = ""
            var attempts = 0
            var accepted = ""
            var duringWrite: (() -> Unit)? = null
            val editor = object : InputConnectionWrapper(original, false) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    preedit = text.toString()
                    return true
                }

                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    attempts++
                    if (attempts == 1) {
                        duringWrite?.invoke()
                        when (interruption) {
                            Interruption.REJECT -> return false
                            Interruption.RESTART -> ime.restartInput(original, info)
                            Interruption.UNKNOWN -> throw IllegalStateException()
                        }
                    }
                    accepted = text.toString()
                    return true
                }
            }
            try {
                ime.restartInput(editor, info)
                val before = settings.lastLanguage
                val target = if (before == InputLanguage.CHINESE) InputLanguage.ENGLISH else InputLanguage.CHINESE
                val subtype = InputMethodSubtype.InputMethodSubtypeBuilder()
                    .setLanguageTag(if (target == InputLanguage.ENGLISH) "en-US" else "zh-CN")
                    .setSubtypeMode("keyboard").build()
                if (repeatDuringWrite) duringWrite = { ime.changeInputMethodSubtype(subtype) }
                panel.onKeyboardAction(KeyboardAction.Text("n"))
                assertTrue(preedit == "n")
                ime.changeInputMethodSubtype(subtype)
                assertEquals(1, attempts)
                assertEquals(before, settings.lastLanguage)
                if (interruption == Interruption.UNKNOWN) {
                    ime.changeInputMethodSubtype(subtype)
                    assertEquals(1, attempts)
                    assertEquals(before, settings.lastLanguage)
                }
                if (interruption == Interruption.REJECT) {
                    if (repeatDuringWrite) {
                        // The editor acknowledges the original preedit only after declining the switch.
                        val start = minOf(info.initialSelStart, info.initialSelEnd).coerceAtLeast(0)
                        service.onUpdateSelection(info.initialSelStart, info.initialSelEnd, start + 1, start + 1, start, start + 1)
                    }
                    panel.onKeyboardAction(KeyboardAction.Text("i"))
                    assertTrue(preedit == "ni")
                    assertEquals(1, attempts)
                    ime.changeInputMethodSubtype(subtype)
                    assertEquals(2, attempts)
                    assertTrue(accepted == "ni")
                    assertEquals(target, settings.lastLanguage)
                }
            } finally {
                ime.restartInput(original, info)
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test fun restartWhileFinishingPinyinForHandwritingKeepsTheNewKeyboardUsable() = withEditor(ordinary = true) {
        instrumentation.waitForIdleSync()
        onMain {
            val panel = checkNotNull(panelOrNull())
            val service = panel.imeService()
            val ime = service.onCreateInputMethodInterface()
            val original = checkNotNull(service.currentInputConnection)
            val info = checkNotNull(service.currentInputEditorInfo)
            var composing = false
            var restarted = false
            var newInput = false
            val editor = object : InputConnectionWrapper(original, false) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (!restarted) composing = !text.isNullOrEmpty()
                    else newInput = text.toString() == "x"
                    return true
                }
                override fun finishComposingText(): Boolean {
                    if (composing && !restarted) {
                        restarted = true
                        ime.restartInput(this, info)
                    }
                    return true
                }
            }
            try {
                ime.restartInput(editor, info)
                panel.onKeyboardAction(KeyboardAction.Text("n"))
                assertTrue(composing)
                fun button(label: Int) = views(panel).first { it.isShown && it.contentDescription == panel.context.getString(label) }
                button(UiR.string.keyboard_tools).performClick()
                button(UiR.string.handwriting_open).performClick()
                assertTrue(restarted)
                assertFalse(panel.isHandwritingOpen)
                assertTrue(views(panel).any { it is KeyboardPanel && it.isShown })
                panel.onKeyboardAction(KeyboardAction.Text("x"))
                assertTrue(newInput)
            } finally { ime.restartInput(original, info) }
        }
    }

    @Test fun heldBackspaceWaitsForTheUserToRetryARefusedClear() = withFirstClearRefused { panel, composing ->
        assertTrue(panel.onClearCompositionRequested())
        assertTrue(composing() == "n")
        val label = panel.context.getString(UiR.string.preedit_clear_retry)
        val retry = views(panel).first { it.isShown && it.contentDescription == label }
        assertTrue(retry.performClick())
        assertFalse(retry.isShown)
    }

    @Test fun rejectedAiTransferClearsTheTemporaryDraftAndRetriesOnlyTheCurrentComposition() {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        AiImeFixtureConfiguration(graph).use { config ->
            config.setEnabled(true)
            withFirstClearRefused { panel, composing ->
                val strip = views(panel).filterIsInstance<CandidateStripView>().single()
                strip.onAiRequested()
                assertFalse(panel.isAiOpen)
                assertTrue(composing() == "n")
                val hint = panel.context.getString(UiR.string.ai_input_hint)
                assertTrue(views(panel).filterIsInstance<TextView>().any { it.hint?.toString() == hint && it.text.isEmpty() })
                strip.onAiRequested()
                assertDraft(panel, ai = true, expected = "n")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun withFirstClearRefused(action: (ZeroInputView, () -> String) -> Unit) = withEditor(ordinary = true) {
        instrumentation.waitForIdleSync()
        onMain {
            val panel = checkNotNull(panelOrNull())
            val service = panel.imeService()
            val ime = service.onCreateInputMethodInterface()
            val original = checkNotNull(service.currentInputConnection)
            val info = checkNotNull(service.currentInputEditorInfo)
            var clears = 0
            var commits = 0
            var composing = ""
            val editor = object : InputConnectionWrapper(original, false) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (text.isNullOrEmpty() && ++clears == 1) return false
                    composing = text.toString()
                    return true
                }
                override fun finishComposingText() = true
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    commits++
                    return false
                }
            }
            try {
                ime.restartInput(editor, info)
                panel.onKeyboardAction(KeyboardAction.Text("n"))
                action(panel) { composing }
                assertEquals(2, clears)
                assertTrue(composing.isEmpty())
                assertEquals(0, commits)
            } finally { ime.restartInput(original, info) }
        }
    }

    @Test fun restartDuringAiOpeningCannotClearTheNewEditorsDraft() {
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        AiImeFixtureConfiguration(graph).use { config ->
            config.setEnabled(true)
            checkPanelRestart(ai = true)
        }
    }

    @Test fun restartDuringStegoOpeningCannotReplaceTheNewEditorsDraft() = checkPanelRestart(ai = false)

    @Suppress("DEPRECATION")
    private fun checkPanelRestart(ai: Boolean) = withEditor(ordinary = true) { activity ->
        instrumentation.waitForIdleSync()
        onMain {
            val panel = checkNotNull(panelOrNull())
            val service = panel.imeService()
            val ime = service.onCreateInputMethodInterface()
            val original = checkNotNull(service.currentInputConnection)
            val info = checkNotNull(service.currentInputEditorInfo)
            val requestConversations = panel.onAiConversationsRequested
            var loads = 0
            fun openPanel() {
                if (ai) views(panel).filterIsInstance<CandidateStripView>().single().onAiRequested()
                else panel.onTextStegoRequested()
            }
            fun type(value: String) {
                val action = KeyboardAction.LiteralText(value)
                if (ai) panel.onAiDraftChanged(action) else panel.onKeyboardAction(action)
            }
            var restarted = false
            val editor = object : InputConnectionWrapper(original, false) {
                override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (text.isNullOrEmpty() && !restarted) {
                        restarted = true
                        ime.restartInput(this, info)
                        openPanel()
                        type("x")
                        assertDraft(panel, ai, "x")
                    }
                    return true
                }
                override fun finishComposingText() = true
            }
            try {
                panel.onAiConversationsRequested = { loads++ }
                ime.restartInput(editor, info)
                panel.onKeyboardAction(KeyboardAction.Text("n"))
                openPanel()
                assertTrue(restarted)
                assertDraft(panel, ai, "x")
                assertEquals(if (ai) 1 else 0, loads)
                type("y")
                assertDraft(panel, ai, "xy")
                assertTrue(activity.editor.text.isEmpty())
            } finally {
                panel.onAiConversationsRequested = requestConversations
                ime.restartInput(original, info)
            }
        }
    }

    private fun assertDraft(panel: ZeroInputView, ai: Boolean, expected: String) {
        assertTrue("The newer panel was closed", if (ai) panel.isAiEditing else panel.isTextStegoOpen)
        val hint = panel.context.getString(if (ai) UiR.string.ai_input_hint else UiR.string.stego_cover_hint)
        assertTrue("The newer draft changed", views(panel).filterIsInstance<TextView>().any {
            it.hint?.toString() == hint && it.text.toString() == expected
        })
    }

    @Test fun queuedSettingsCannotClearTheNewEditorsStegoDraft() = withEditor(ordinary = true) { activity ->
        val settings = (activity.application as ZeroInputApplication).graph.settings
        val sound = settings.soundEffectsEnabled
        try {
            instrumentation.waitForIdleSync()
            onMain {
                val panel = checkNotNull(panelOrNull())
                val service = panel.imeService()
                val info = checkNotNull(service.currentInputEditorInfo)
                panel.onTextStegoRequested()
                panel.onKeyboardAction(KeyboardAction.LiteralText("old"))
                assertDraft(panel, false, "old")
                settings.soundEffectsEnabled = !sound
                service.onStartInput(info, restarting = true)
                panel.onTextStegoRequested()
                panel.onKeyboardAction(KeyboardAction.LiteralText("x"))
                assertDraft(panel, false, "x")
            }
            instrumentation.waitForIdleSync()
            onMain {
                val panel = checkNotNull(panelOrNull())
                panel.onKeyboardAction(KeyboardAction.LiteralText("y"))
                assertDraft(panel, false, "xy")
                assertTrue(activity.editor.text.isEmpty())
                settings.soundEffectsEnabled = sound
            }
            await { panelOrNull()?.isTextStegoOpen == false }
        } finally { onMain { settings.soundEffectsEnabled = sound } }
    }

    @Test fun queuedSettingsCannotCloseTheNewEditorsShapeQuery() = withEditor { activity ->
        val settings = (activity.application as ZeroInputApplication).graph.settings
        val sound = settings.soundEffectsEnabled
        try {
            for (betweenSessions in listOf(false, true)) {
                instrumentation.waitForIdleSync()
                onMain {
                    val service = checkNotNull(panelOrNull()).imeService()
                    val info = checkNotNull(service.currentInputEditorInfo)
                    if (betweenSessions) service.onFinishInput()
                    settings.soundEffectsEnabled = !sound
                    service.onStartInput(info, restarting = !betweenSessions)
                    checkNotNull(find(UiR.string.shape_open)).performClick()
                    val panel = checkNotNull(panelOrNull())
                    assertTrue(panel.isShapeLookupOpen)
                    panel.onShapeAction(KeyboardAction.Text("q"))
                }
                instrumentation.waitForIdleSync()
                onMain {
                    val panel = checkNotNull(panelOrNull())
                    assertTrue("Old settings closed the new query", panel.isShapeLookupOpen)
                    assertEquals(!sound, views(panel).filterIsInstance<KeyboardPanel>().single().keySoundEffectsEnabled)
                    assertTrue(activity.editor.text.isEmpty())
                    settings.soundEffectsEnabled = sound
                }
                // A change belonging to this session must still clear the query.
                await { panelOrNull()?.isShapeLookupOpen == false }
            }
        } finally {
            onMain { settings.soundEffectsEnabled = sound }
        }
    }

    @Test fun symbolPageHyphenReachesAnOtherwiseHiddenPackCandidate() = withEditor { activity ->
        val graph = (activity.application as ZeroInputApplication).graph
        val dictionary = (1..8).joinToString("") { "a$it\t前$it\n" } + "a-b\t丁\n"
        val archive = languagePackArchive("symbol-" + java.util.UUID.randomUUID(), "Symbol fixture", dictionary.toByteArray())
        val pack = archive.inputStream().use(graph.languagePacks::install)
        fun candidate() = views(checkNotNull(panelOrNull())).filterIsInstance<TextView>()
            .firstOrNull { it.isShown && it.text.toString() == "丁" }
        try {
            graph.refreshLanguagePacks()
            onMain { graph.settings.selectLanguage(InputLanguage.CHINESE, pack.key) }
            await { (find(UiR.string.key_language) as? TextView)?.text == activity.getString(UiR.string.language_short_pack) }
            graph.engineExecutor.submit {}.get(20, java.util.concurrent.TimeUnit.SECONDS)
            instrumentation.waitForIdleSync()
            onMain { key("a").performClick() }
            await { activity.editor.text.toString() == "a" && candidate() == null }
            tap(UiR.string.key_symbols)
            onMain { key("-").performClick() }
            await { activity.editor.text.toString() == "a-" }
            tap(UiR.string.key_letters)
            onMain { key("b").performClick() }
            await { activity.editor.text.toString() == "a-b" && candidate() != null }
            onMain { checkNotNull(candidate()).performClick() }
            await { activity.editor.text.toString() == "丁" }
        } finally {
            graph.languagePacks.remove(pack)
            graph.refreshLanguagePacks()
        }
    }

    @Test fun exactPackWordCanBeTappedOrConfirmedWithSpaceBeforeLongerCompletions() = withEditor { activity ->
        val graph = (activity.application as ZeroInputApplication).graph
        val rows = "aa\tstart\na\tshort\n" + (1..7).joinToString("") { "aa\tmore$it\n" }
        val archive = languagePackArchive("exact-" + java.util.UUID.randomUUID(), "Exact fixture", rows.toByteArray())
        val pack = archive.inputStream().use(graph.languagePacks::install)
        fun shortWord() = views(checkNotNull(panelOrNull())).filterIsInstance<TextView>()
            .firstOrNull { it.isShown && it.text.toString() == "short" }
        try {
            graph.refreshLanguagePacks()
            onMain { graph.settings.selectLanguage(InputLanguage.CHINESE, pack.key) }
            await { (find(UiR.string.key_language) as? TextView)?.text == activity.getString(UiR.string.language_short_pack) }
            graph.engineExecutor.submit {}.get(20, java.util.concurrent.TimeUnit.SECONDS)
            instrumentation.waitForIdleSync()
            onMain { key("a").performClick() }
            await { shortWord() != null }
            onMain { checkNotNull(shortWord()).performClick() }
            await { activity.editor.text.toString() == "short" }
            onMain { key("a").performClick() }
            await { activity.editor.text.toString() == "shorta" && shortWord() != null }
            onMain { checkNotNull(panelOrNull()).onKeyboardAction(KeyboardAction.Space) }
            await { activity.editor.text.toString() == "shortshort " }
        } finally {
            graph.languagePacks.remove(pack)
            graph.refreshLanguagePacks()
        }
    }

    @Test fun mixedPackKeepsLeadingDigitsLiteralAndAcceptsDigitsInsideCodes() = withEditor { activity ->
        val graph = (activity.application as ZeroInputApplication).graph
        val version = "digit-" + java.util.UUID.randomUUID()
        fun install(rows: String) = languagePackArchive(version, "Digit fixture", rows.toByteArray())
            .inputStream().use(graph.languagePacks::install)
        val pack = install("9\t跳过\n9b\t跳过\n-b\t跳过\n_b\t跳过\na9b\t丁\n")
        fun candidate(word: String) = views(checkNotNull(panelOrNull())).filterIsInstance<TextView>()
            .firstOrNull { it.isShown && it.text.toString() == word }
        fun digit(page: Int) {
            tap(UiR.string.key_symbols)
            tap(page)
            onMain { key("9").performClick() }
            tap(UiR.string.key_letters)
        }
        try {
            assertThrows(IllegalArgumentException::class.java) { install("9\t丁\n") }
            graph.refreshLanguagePacks()
            onMain { graph.settings.selectLanguage(InputLanguage.CHINESE, pack.key) }
            await { (find(UiR.string.key_language) as? TextView)?.text == activity.getString(UiR.string.language_short_pack) }
            graph.engineExecutor.submit {}.get(20, java.util.concurrent.TimeUnit.SECONDS)
            instrumentation.waitForIdleSync()
            digit(UiR.string.key_numbers)
            digit(UiR.string.key_more_symbols)
            await { activity.editor.text.toString() == "99" && candidate("跳过") == null &&
                BaseInputConnection.getComposingSpanStart(activity.editor.text) == -1 }
            onMain { key("a").performClick() }
            digit(UiR.string.key_numbers)
            onMain { key("b").performClick() }
            await { activity.editor.text.toString() == "99a9b" && candidate("丁") != null }
            onMain { checkNotNull(candidate("丁")).performClick() }
            await { activity.editor.text.toString() == "99丁" }
        } finally {
            graph.languagePacks.remove(pack)
            graph.refreshLanguagePacks()
        }
    }

    @Test fun clearingCompositionLoadsAReplacedPackBeforeTheNextWord() =
        checkDeferredPackReplacement(moveCursor = false)

    @Test fun movingTheCursorLoadsAReplacedPackBeforeTheNextWord() =
        checkDeferredPackReplacement(moveCursor = true)

    private fun checkDeferredPackReplacement(moveCursor: Boolean) = withEditor { activity ->
        val graph = (activity.application as ZeroInputApplication).graph
        val version = "edit-${java.util.UUID.randomUUID()}"
        fun install(word: String) = languagePackArchive(version, "Input fixture", word)
            .inputStream().use(graph.languagePacks::install).also { graph.refreshLanguagePacks() }
        fun drainPreparation() {
            instrumentation.waitForIdleSync()
            graph.engineExecutor.submit {}.get(20, java.util.concurrent.TimeUnit.SECONDS)
            instrumentation.waitForIdleSync()
        }
        fun type() = onMain {
            val panel = checkNotNull(panelOrNull())
            "nihao".forEach { panel.onKeyboardAction(KeyboardAction.Text(it.toString())) }
        }
        fun candidate(word: String) = views(checkNotNull(panelOrNull())).filterIsInstance<TextView>()
            .firstOrNull { it.isShown && it.text.toString() == word }
        var pack = install("原词典")
        try {
            onMain { graph.settings.selectLanguage(InputLanguage.CHINESE, pack.key) }
            await { (find(UiR.string.key_language) as? TextView)?.text == activity.getString(UiR.string.language_short_pack) }
            drainPreparation()
            type()
            await { candidate("原词典") != null && activity.editor.text.toString() == "nihao" }
            pack = install("新词典")
            drainPreparation()
            onMain {
                assertNotNull("The current word must keep its dictionary", candidate("原词典"))
                if (moveCursor) activity.editor.setSelection(0)
                else assertTrue(checkNotNull(panelOrNull()).onClearCompositionRequested())
            }
            await { candidate("原词典") == null && BaseInputConnection.getComposingSpanStart(activity.editor.text) == -1 }
            drainPreparation()
            type()
            onMain {
                val next = candidate("新词典")
                assertNotNull("The next word still used the retired dictionary", next)
                checkNotNull(next).performClick()
            }
            await { activity.editor.text.toString() == if (moveCursor) "新词典nihao" else "新词典" }
        } finally {
            graph.languagePacks.remove(pack)
            graph.refreshLanguagePacks()
        }
    }

    @Test fun dictionaryNotificationCannotResetInputStartedAfterItWasQueued() =
        checkDelayedNotification(betweenSessions = false)

    @Test fun dictionaryNotificationWithoutAnEditorCannotResetTheNextSession() =
        checkDelayedNotification(betweenSessions = true)

    private fun checkDelayedNotification(betweenSessions: Boolean) = withEditor { activity ->
        val graph = (activity.application as ZeroInputApplication).graph
        instrumentation.waitForIdleSync()
        onMain {
            val panel = checkNotNull(panelOrNull())
            val service = panel.imeService()
            val info = checkNotNull(service.currentInputEditorInfo)
            // Start input on the same binding before the queued main-thread reset runs.
            if (betweenSessions) service.onFinishInput()
            graph.dictionaryEdits.onPublished()
            service.onStartInput(info, restarting = !betweenSessions)
            panel.onKeyboardAction(KeyboardAction.Text("n"))
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertTrue("New preedit was lost", activity.editor.text.toString() == "n")
            assertEquals(0, BaseInputConnection.getComposingSpanStart(activity.editor.text))
            checkNotNull(panelOrNull()).onKeyboardAction(KeyboardAction.Text("i"))
        }
        await { activity.editor.text.toString() == "ni" }
        // A publication for the current editor must still invalidate the current composition.
        onMain { graph.dictionaryEdits.onPublished() }
        await { activity.editor.text.isEmpty() && BaseInputConnection.getComposingSpanStart(activity.editor.text) == -1 }
    }

    @Test fun movingTheSelectionRetiresTheToolbarCopyPress() = checkCopyPress(toolbar = true)

    @Test fun movingTheSelectionRetiresTheClipboardPanelCopyPress() = checkCopyPress(toolbar = false)

    private fun checkCopyPress(toolbar: Boolean) = withEditor {
        val panel = onMain { checkNotNull(panelOrNull()) }
        val service = onMain { panel.imeService() }
        val label = panel.context.getString(UiR.string.secure_clipboard_copy_selection)
        fun button() = views(panel).firstOrNull {
            it.isShown && it.isEnabled && it.width > 0 &&
                (if (toolbar) it.contentDescription == label else it is TextView && it.text.toString() == label)
        }
        var requests = 0
        val original = onMain {
            service.onUpdateSelection(0, 0, 0, 2, -1, -1)
            checkNotNull(find(if (toolbar) UiR.string.keyboard_tools else UiR.string.secure_clipboard_open)).performClick()
            panel.onCopySelectionRequested.also { panel.onCopySelectionRequested = { requests++ } }
        }
        try {
            await { button() != null }
            fun tap(queued: Boolean, interrupt: () -> Unit) = onMain {
                val copy = checkNotNull(button())
                val time = SystemClock.uptimeMillis()
                fun send(action: Int) {
                    val event = MotionEvent.obtain(time, time, action, copy.width / 2f, copy.height / 2f, 0)
                    try { assertTrue(copy.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
                send(MotionEvent.ACTION_DOWN)
                if (queued) send(MotionEvent.ACTION_UP)
                interrupt()
                if (!queued) send(MotionEvent.ACTION_UP)
            }
            // Equal lengths must not make two different editor selections interchangeable.
            tap(queued = false) { service.onUpdateSelection(0, 2, 2, 4, -1, -1) }
            instrumentation.waitForIdleSync()
            onMain { assertEquals("Held copy reached a different selection", 0, requests) }
            tap(queued = true) { service.onUpdateSelection(2, 4, 4, 6, -1, -1) }
            instrumentation.waitForIdleSync()
            onMain { assertEquals("Posted copy reached a different selection", 0, requests) }
            tap(queued = false) {
                panel.dispatchWindowFocusChanged(false)
                panel.dispatchWindowFocusChanged(true)
            }
            instrumentation.waitForIdleSync()
            onMain { assertEquals("A copy press survived losing focus", 0, requests) }
            tap(queued = true) {
                assertTrue(panel.navigateBack())
                checkNotNull(find(if (toolbar) UiR.string.keyboard_tools else UiR.string.secure_clipboard_open)).performClick()
            }
            instrumentation.waitForIdleSync()
            onMain { assertEquals("A queued copy survived closing the panel", 0, requests) }
            await { button() != null }
            tap(queued = false) { service.onUpdateSelection(4, 6, 4, 6, -1, -1) }
            instrumentation.waitForIdleSync()
            onMain { assertEquals("A repeated selection report cancelled a fresh copy", 1, requests) }
        } finally {
            onMain { panel.onCopySelectionRequested = original }
        }
    }

    @Test fun systemBackReturnsThroughEmojiSearchAndPanelBeforeHidingTheIme() = withEditor {
        onMain { find(UiR.string.keyboard_tools)?.performClick() }
        tap(UiR.string.expression_smileys)
        tap(UiR.string.expression_search)
        back()
        await { panelOrNull() != null && find(UiR.string.expression_search) != null }
        back()
        await { panelOrNull()?.canNavigateBack == false }
        back()
        await { panelOrNull() == null }
    }

    @Test fun tapSegmentBetweenInitialsAppliesImmediatelyAndRepeatedTapKeepsOneBoundary() = withEditor { activity ->
        onMain {
            val language = checkNotNull(find(UiR.string.key_language)) as TextView
            if (language.text.toString() == "En") language.performClick()
        }
        await {
            (find(UiR.string.key_language) as? TextView)?.text.toString() == "中" &&
                panelOrNull()?.renderedEngineStatus == InputEngineStatus.READY
        }
        touchKey(KeyboardAction.Text("c")) { key("c") }
        await { find(UiR.string.pinyin_separator) != null }
        repeat(2) { touchKey(KeyboardAction.InsertPinyinSeparator) { checkNotNull(find(UiR.string.pinyin_separator)) } }
        touchKey(KeyboardAction.Text("h")) { key("h") }
        touchKey(KeyboardAction.Enter) { checkNotNull(find(UiR.string.key_enter)) }
        await { activity.editor.text.toString() == "c'h" }
    }

    @Test fun externalCursorMoveKeepsTextAndDeletesAtTheNewPosition() = withEditor { activity ->
        onMain { for (letter in "nihao") key(letter.toString()).performClick() }
        await { activity.editor.text.length >= 5 }
        val original = onMain { activity.editor.text.toString() }
        onMain { activity.editor.setSelection(2) }
        await { find(UiR.string.pinyin_separator) == null }
        onMain { key(activity.getString(UiR.string.key_backspace)).performClick() }
        await { activity.editor.text.toString() == original.removeRange(1, 2) }
        onMain { assertEquals(1, activity.editor.selectionStart) }
    }

    @Test fun screenSwipeChangesEmojiCategoryWithoutCommittingText() = withEditor { activity ->
        onMain { find(UiR.string.keyboard_tools)?.performClick() }
        tap(UiR.string.expression_smileys)
        tap(UiR.string.expression_custom)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(400)
        val previous = onMain { selectedEmojiCategory() }
        var touches = 0
        onMain {
            val panel = checkNotNull(panelOrNull())
            val original = panel.onTouchStarted
            panel.onTouchStarted = { touches++; original() }
        }
        val bounds = onMain {
            val grid = views(checkNotNull(panelOrNull())).filterIsInstance<androidx.recyclerview.widget.RecyclerView>()
                .first { it.isShown }
            val position = IntArray(2).also(grid::getLocationOnScreen)
            android.graphics.Rect(position[0], position[1], position[0] + grid.width, position[1] + grid.height)
        }
        val start = bounds.left + bounds.width() * 4 / 5
        val end = bounds.left + bounds.width() / 5
        injectSwipe(start, end, bounds.centerY())
        assertEquals("Synthetic swipe must reach the IME: " + bounds, 1, onMain { touches })
        await { selectedEmojiCategory() != previous }
        onMain { assertTrue(activity.editor.text.isEmpty()) }
    }

    private fun selectedEmojiCategory(): String = views(checkNotNull(panelOrNull()))
        .filterIsInstance<dev.zeroinput.ime.ui.EmojiPanelView>().single().let(::views)
        .first { it.isShown && it.isSelected && it.contentDescription != null }.contentDescription.toString()

    private fun withEditor(ordinary: Boolean = false, action: (InputFixtureActivity) -> Unit) {
        val originalIme = shell("settings get secure default_input_method").trim()
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val options = graph.settings.chineseInputOptions
        val language = graph.settings.lastLanguage
        val learning = graph.settings.learningEnabled
        val pack = graph.settings.lastLanguagePackKey
        var activity: InputFixtureActivity? = null
        try {
            onMain {
                graph.settings.chineseInputOptions = ChineseInputOptions()
                graph.settings.lastLanguage = InputLanguage.CHINESE
                graph.settings.lastLanguagePackKey = null
                graph.settings.learningEnabled = ordinary
            }
            val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
            shell("ime enable $method")
            shell("ime set $method")
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("input_type", InputType.TYPE_CLASS_TEXT)
                .putExtra("ordinary_fixture", ordinary)) as InputFixtureActivity
            ClipboardDeviceTestSupport.showFixtureKeyboard(activity)
            await { panelOrNull() != null }
            action(activity)
        } finally {
            activity?.let { onMain { it.finish() } }
            onMain {
                graph.settings.chineseInputOptions = options
                graph.settings.lastLanguage = language
                graph.settings.lastLanguagePackKey = pack
                graph.settings.learningEnabled = learning
            }
            if (originalIme.isNotBlank() && originalIme != "null") shell("ime set $originalIme")
        }
    }

    private fun panelOrNull(): ZeroInputView? = WindowInspector.getGlobalWindowViews().flatMap(::views)
        .filterIsInstance<ZeroInputView>().firstOrNull { it.isShown }
    private fun find(label: Int): View? = panelOrNull()?.let(::views)?.firstOrNull {
        it.isShown && it.contentDescription == it.context.getString(label)
    }
    private fun touchKey(expected: KeyboardAction, view: () -> View) {
        instrumentation.waitForIdleSync()
        val panel = onMain { checkNotNull(panelOrNull()) }
        val location = onMain {
            val key = view()
            check(key.width > 0 && key.height > 0)
            IntArray(2).also(key::getLocationOnScreen).let { (x, y) -> x + key.width / 2f to y + key.height / 2f }
        }
        var delivered = false
        val original = onMain {
            panel.onKeyboardAction.also { forward ->
                panel.onKeyboardAction = { action ->
                    delivered = action == expected
                    forward(action)
                }
            }
        }
        try {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, location.first, location.second, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
                finally { event.recycle() }
            }
            await { delivered }
        } finally {
            onMain { panel.onKeyboardAction = original }
        }
    }
    private fun tap(label: Int) { onMain { checkNotNull(find(label)).performClick() }; instrumentation.waitForIdleSync() }
    private fun back() {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(400)
        if (InstrumentationRegistry.getArguments().getString("edgeBack") == "true") {
            val display = instrumentation.targetContext.resources.displayMetrics
            // Android excludes the IME's bottom region from system back gestures.
            val y = onMain {
                val position = IntArray(2)
                checkNotNull(panelOrNull()).getLocationOnScreen(position)
                (position[1] / 2).coerceAtLeast(32)
            }
            val end = display.widthPixels * 3 / 4
            injectSwipe(1, end, y)
        } else shell("input keyevent 4")
    }

    private fun injectSwipe(start: Int, end: Int, y: Int) {
        val down = SystemClock.uptimeMillis()
        for (step in 0..16) {
            val action = when (step) {
                0 -> android.view.MotionEvent.ACTION_DOWN
                16 -> android.view.MotionEvent.ACTION_UP
                else -> android.view.MotionEvent.ACTION_MOVE
            }
            val x = start + (end - start) * step / 16f
            android.view.MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y.toFloat(), 0).also { event ->
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue("Synthetic touch injection must succeed", instrumentation.uiAutomation.injectInputEvent(event, true)) }
                finally { event.recycle() }
            }
            SystemClock.sleep(16)
        }
    }
    private fun key(label: String): View = views(checkNotNull(panelOrNull())).filterIsInstance<KeyboardPanel>()
        .single { it.isShown }.let(::views).first {
            it.isShown && (it.contentDescription == label || it is TextView && it.text.toString() == label)
        }
    private fun views(root: View): List<View> = listOf(root) + if (root is ViewGroup)
        (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(50)
        }
        val state = onMain {
            "panel=" + (panelOrNull() != null) + ", search=" + (find(UiR.string.expression_search) != null) +
                ", closeSearch=" + (find(UiR.string.expression_close_search) != null)
        }
        if (InstrumentationRegistry.getArguments().getString("captureInteractions") == "true") {
            val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "interaction-failure.png")
                    .outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            } finally { image.recycle() }
        }
        fail("Public fixture did not reach the expected interaction state: " + state)
    }
    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }
    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText() }
    }
}
