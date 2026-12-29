package dev.zeroinput.ime

import android.content.Intent
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputConnectionWrapper
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.auth.SecureClipboardUnlockActivity
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.PrivateDraftAction
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.security.AuthenticationGrant
import dev.zeroinput.userdata.SecureClipboardVault
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class PrivateDraftAndShapeIntegrationTest {
    private val graph get() = (Device.context.applicationContext as ZeroInputApplication).graph

    @Test fun keyboardOffersForegroundImportInAppCompletionMessageFields() {
        val previousVaultState = graph.settings.secureClipboardEnabled
        val previousGuardOptions = graph.clipboardGuardPreferences.options
        val activity = startEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE or
            InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)
        try {
            Device.onMain {
                graph.settings.secureClipboardEnabled = true
                graph.clipboardGuardPreferences.options = previousGuardOptions.copy(
                    listening = false,
                    clearMode = dev.zeroinput.ime.clipboardguard.ClipboardClearMode.NONE,
                    foregroundImport = true,
                )
            }
            Device.showFixtureKeyboard(activity)
            clickDescription(UiR.string.secure_clipboard_open)
            Device.await("App completion message fields should show the explicit import action") {
                onMain { Device.context.getString(R.string.import_title) in labels(keyboard()) }
            }
        } finally {
            Device.onMain {
                graph.clipboardGuardPreferences.options = previousGuardOptions
                graph.settings.secureClipboardEnabled = previousVaultState
                activity.finish()
            }
        }
    }

    @Test fun firstPrivateDraftTapExplainsTheDraftAndCanCancelBeforeAuthentication() {
        assumeTrue(!graph.settings.privateDraftEnabled)
        val clipboardEnabled = graph.settings.secureClipboardEnabled
        val activity = startEditor()
        val monitor = Device.instrumentation.addMonitor(SecureClipboardUnlockActivity::class.java.name, null, false)
        try {
            Device.onMain { graph.settings.secureClipboardEnabled = false }
            Device.showFixtureKeyboard(activity)
            clickDescription(UiR.string.private_draft_open)
            val next = Device.context.getString(R.string.clipboard_guide_continue)
            Device.await { Device.findText(next)?.isVisibleToUser == true }
            Device.onMain {
                val guide = WindowInspector.getGlobalWindowViews().single { root ->
                    root.findViewById<TextView>(android.R.id.button1)?.text == next
                }
                assertTrue(Device.context.getString(R.string.private_draft_guide_title) in labels(guide))
                assertEquals(Device.context.getString(R.string.private_draft_guide_text),
                    guide.findViewById<TextView>(android.R.id.message)?.text?.toString())
            }
            Device.click(Device.context.getString(R.string.cancel))
            Device.await { Device.findText(next) == null }
            assertEquals(0, monitor.hits)
            assertFalse(graph.settings.privateDraftEnabled)
            assertFalse(graph.settings.secureClipboardEnabled)
        } finally {
            Device.instrumentation.removeMonitor(monitor)
            Device.onMain { activity.finish(); graph.settings.secureClipboardEnabled = clipboardEnabled }
        }
    }

    @Test fun privateDraftAuthenticatesToggleAndWritesOnlyOnExplicitCompletion() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("clipboardTestPin") == "2468")
        assumeTrue(!graph.settings.privateDraftEnabled && graph.secureClipboard.count() == 0)
        val clipboardEnabled = graph.settings.secureClipboardEnabled
        val saveCopy = graph.settings.savePrivateDraftOnSubmit
        val monitor = Device.instrumentation.addMonitor(SecureClipboardUnlockActivity::class.java.name, null, false)
        val activity = startEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE or
            InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE)
        try {
            Device.showFixtureKeyboard(activity)
            clickDescription(UiR.string.private_draft_open)
            if (!clipboardEnabled) {
                val continueLabel = Device.context.getString(R.string.clipboard_guide_continue)
                Device.await { Device.findText(continueLabel)?.isVisibleToUser == true }
                fun guideWindow() = WindowInspector.getGlobalWindowViews().single { root ->
                    root.findViewById<TextView>(android.R.id.message)?.isShown == true &&
                        root.findViewById<TextView>(android.R.id.button1)?.text == continueLabel
                }
                Device.onMain {
                    val guide = guideWindow()
                    keyboard().onPrivateDraftRequested(true)
                    assertSame(guide, guideWindow())
                }
                Device.click(continueLabel)
            }
            authenticate()
            Device.await("Authenticated toggle should enable private input") { graph.settings.privateDraftEnabled }
            Device.showFixtureKeyboard(activity)
            awaitButton(UiR.string.private_draft_save_close)
            assertEquals(1, monitor.hits)
            selectPrivatePinyinCandidate(activity)
            rejectTruncatedPrivateDraft(activity)
            enterDraft(activity, "public draft")
            clickButton(UiR.string.private_draft_preview)
            Device.onMain {
                assertTrue(labels(keyboard()).contains("public draft"))
                keyboard().onKeyboardAction(KeyboardAction.LiteralText("!"))
                assertTrue(labels(keyboard()).contains("public draft!"))
                keyboard().onKeyboardAction(KeyboardAction.Backspace)
            }
            clickButton(UiR.string.private_draft_mask)
            Device.onMain { assertFalse(labels(keyboard()).contains("public draft")) }
            assertEquals(0, graph.secureClipboard.count())
            clickButton(UiR.string.private_draft_save_close)
            Device.await { graph.secureClipboard.count() == 1 }
            val id = graph.secureClipboard.summaries().single().id
            assertEquals("public draft".length, graph.secureClipboard.metadata(grant()).single().valueLength)
            val grant = grant()
            assertEquals("public draft", graph.secureClipboard.read(id, grant))
            assertThrows(IllegalArgumentException::class.java) { graph.secureClipboard.read(id, grant) }
            Device.onMain {
                assertEquals("", activity.editor.text.toString())
                assertFalse(keyboard().isPrivateDraftOpen)
            }
            assertEquals(1, monitor.hits)
            pasteFirstItem(activity)
            assertEquals(2, monitor.hits)
            Device.onMain { graph.settings.savePrivateDraftOnSubmit = true }
            checkSavedSubmission(activity, id, restart = false)
            checkSavedSubmission(activity, id, restart = true)
            reopenDraft(activity)
            enterDraft(activity, "public saved submit")
            clickButton(UiR.string.private_draft_save_submit)
            Device.await { graph.secureClipboard.count() == 2 }
            Device.await { onMain { activity.editor.text.toString() == "public saved submit" } }
            checkDirectSubmission(activity, keepCopy = true, "public direct submit")
            checkDirectSubmission(activity, keepCopy = false, "public submit only")
            assertEquals(2, monitor.hits)
            reopenDraft(activity)
            clickDescription(UiR.string.private_draft_disable)
            authenticate()
            Device.await { !graph.settings.privateDraftEnabled }
            assertEquals(3, monitor.hits)
            assertThrows(CancellationException::class.java) {
                graph.secureClipboard.addPrivateDraft("public rejected".toCharArray(),
                    graph.secureClipboard.captureGeneration()) { true }
            }
            assertEquals(2, graph.secureClipboard.count())
        } finally {
            Device.instrumentation.removeMonitor(monitor)
            Device.onMain {
                if (graph.settings.privateDraftEnabled) graph.settings.setPrivateDraftEnabled(false, grant())
                graph.settings.savePrivateDraftOnSubmit = saveCopy
                graph.settings.secureClipboardEnabled = clipboardEnabled
                activity.finish()
            }
            graph.secureClipboard.summaries().forEach { graph.secureClipboard.remove(it.id, grant()) }
        }
    }

    private fun checkDirectSubmission(activity: InputFixtureActivity, keepCopy: Boolean, sample: String) {
        Device.onMain {
            graph.settings.savePrivateDraftOnSubmit = keepCopy
            activity.editor.setText("")
        }
        reopenDraft(activity)
        enterDraft(activity, sample)
        Device.onMain {
            val visible = labels(keyboard())
            assertEquals(keepCopy, Device.context.getString(UiR.string.private_draft_save_submit) in visible)
            assertTrue(Device.context.getString(UiR.string.private_draft_save_close) in visible)
        }
        clickButton(UiR.string.private_draft_submit_only)
        Device.await { onMain { activity.editor.text.toString() == sample } }
        assertEquals(2, graph.secureClipboard.count())
    }

    @Suppress("DEPRECATION") // Simulate an editor restarting input synchronously from commitText.
    private fun checkSavedSubmission(activity: InputFixtureActivity, initialItem: String, restart: Boolean) {
        reopenDraft(activity)
        Device.instrumentation.waitForIdleSync()
        val service = onMain { keyboard().imeService() }
        val ime = onMain { service.onCreateInputMethodInterface() }
        val original = onMain { checkNotNull(service.currentInputConnection) }
        val info = onMain { checkNotNull(service.currentInputEditorInfo) }
        var attempts = 0
        val editor = object : InputConnectionWrapper(original, false) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                attempts++
                if (!restart) return false
                if (attempts == 1) {
                    keyboard().onPrivateDraftFinished(PrivateDraftAction.SUBMIT_ONLY)
                    ime.restartInput(original, info)
                    if (!keyboard().isPrivateDraftOpen) keyboard().openPrivateDraft()
                    keyboard().onKeyboardAction(KeyboardAction.LiteralText("new"))
                }
                return true
            }
        }
        try {
            Device.onMain {
                ime.restartInput(editor, info)
                if (!keyboard().isPrivateDraftOpen) keyboard().openPrivateDraft()
            }
            awaitButton(UiR.string.private_draft_save_submit)
            Device.onMain {
                val panel = keyboard()
                assertSame("The fixture must own the connection", editor, service.currentInputConnection)
                assertTrue(panel.isPrivateDraftOpen)
                panel.onKeyboardAction(KeyboardAction.LiteralText("public restart"))
                assertTrue("Submission fixture should have a fresh draft", "•".repeat("public restart".length) in labels(panel))
            }
            clickButton(UiR.string.private_draft_save_submit)
            Device.await("Saved draft was not submitted") { onMain { attempts > 0 } }
            Device.onMain {
                assertEquals(1, attempts)
                assertEquals(restart, keyboard().isPrivateDraftOpen)
                if (restart) assertTrue(labels(keyboard()).contains("•••"))
                assertTrue(activity.editor.text.isEmpty())
            }
            val saved = graph.secureClipboard.summaries().single { it.id != initialItem }
            assertTrue(graph.secureClipboard.read(saved.id, grant()) == "public restart")
            assertTrue(graph.secureClipboard.remove(saved.id, grant()))
        } finally {
            Device.onMain { ime.restartInput(original, info) }
        }
    }

    @Test fun registeredKeyboardAndBothSubtypeLabelsIdentifyTheProduct() {
        val context = Device.context
        val manager = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        val method = manager.inputMethodList.single { it.packageName == context.packageName }
        assertEquals(context.getString(R.string.input_method_name), method.loadLabel(context.packageManager).toString())
        val labels = (0 until method.subtypeCount).associate { i ->
            val subtype = method.getSubtypeAt(i)
            subtype.languageTag to subtype.getDisplayName(context, method.packageName, method.serviceInfo.applicationInfo).toString()
        }
        assertEquals(mapOf("zh-CN" to context.getString(R.string.subtype_chinese),
            "en-US" to context.getString(R.string.subtype_english)), labels)
        assertTrue(labels.values.all { it.contains("zero fish input") })
    }

    @Test fun pinyinSeedAndRadicalLookupCommitOnlyTheChosenResult() {
        assumeTrue(!graph.settings.privateDraftEnabled)
        val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
        val original = Device.shell("settings get secure default_input_method").trim()
        val enabled = Device.shell("ime list -s").lineSequence().any { it.trim() == method }
        var fixture: InputFixtureActivity? = null
        try {
            if (!enabled) Device.shell("ime enable $method")
            if (original != method) Device.shell("ime set $method")
            val activity = startEditor().also { fixture = it }
            Device.showFixtureKeyboard(activity)
            openShape()
            "qing".forEach { letter -> clickText(letter.toString()) }
            Device.await("The offline index should return the pinyin seed") { onMain { choice("青") != null } }
            Device.onMain {
                val seed = checkNotNull(choice("青")) as TextView
                assertTrue(seed.text.contains("jīng"))
                assertTrue(seed.performLongClick())
                assertTrue(views(keyboard()).filterIsInstance<TextView>().any { it.isShown && "blue, green" in it.text })
                assertEquals("", activity.editor.text.toString())
            }
            clickDescription(UiR.string.shape_reset)
            Device.onMain { checkNotNull(choice("青")).performClick() }
            Device.await("Characters containing the selected shape should be available") { onMain { choice("清") != null } }
            Device.onMain {
                assertEquals("", activity.editor.text.toString())
                assertTrue(checkNotNull(choice("清")).contentDescription.toString().contains("qīng"))
                checkNotNull(choice("清")).performClick()
            }
            Device.await { onMain { activity.editor.text.toString() == "清" } }
            openShape()
            Device.onMain { checkNotNull(choice("水")).performClick() }
            Device.await { onMain { views(keyboard()).any { it.isShown && it.contentDescription?.startsWith("法 fǎ") == true } } }
            val results = onMain {
                views(keyboard()).filterIsInstance<androidx.recyclerview.widget.RecyclerView>()
                    .single { it.isShown && (it.adapter?.itemCount ?: 0) > 12 }
            }
            Device.onMain {
                assertTrue(results.canScrollVertically(1))
                results.scrollToPosition(12)
            }
            Device.await {
                onMain { (results.layoutManager as androidx.recyclerview.widget.GridLayoutManager)
                    .findLastVisibleItemPosition() >= 12 }
            }
            Device.onMain { assertEquals("清", activity.editor.text.toString()) }
        } finally {
            fixture?.let { Device.onMain { it.finish() } }
            if (original != method && original.isNotBlank() && original != "null") Device.shell("ime set $original")
            if (!enabled) Device.shell("ime disable $method")
        }
    }

    private fun startEditor(type: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE) = Device.instrumentation.startActivitySync(
        Intent(Device.context, InputFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("ordinary_fixture", true).putExtra("input_type", type),
    ) as InputFixtureActivity

    private fun reopenDraft(activity: InputFixtureActivity) {
        Device.onMain {
            activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(activity.editor)
        }
        Device.showFixtureKeyboard(activity)
        awaitButton(UiR.string.private_draft_save_close)
    }

    private fun pasteFirstItem(activity: InputFixtureActivity) {
        clickDescription(UiR.string.secure_clipboard_open)
        val item = Device.context.getString(R.string.secure_clipboard_ordinal, 1)
        Device.await("The saved draft should appear in the clipboard") { onMain { item in labels(keyboard()) } }
        clickText(item)
        authenticate()
        Device.await("The source editor should regain focus") { onMain { activity.hasWindowFocus() } }
        Device.onMain {
            activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(activity.editor, 0)
        }
        awaitButton(UiR.string.secure_clipboard_confirm_paste)
        Device.onMain { assertEquals("", activity.editor.text.toString()) }
        clickButton(UiR.string.secure_clipboard_confirm_paste)
        Device.await { onMain { activity.editor.text.toString() == "public draft" } }
        Device.onMain { activity.editor.setText("") }
    }

    private fun authenticate() {
        Device.await("System credential input should be focused") {
            Device.shell("dumpsys window").lineSequence().any { line ->
                "mCurrentFocus=Window{" in line && line.trimEnd().endsWith(" BiometricPrompt}")
            }
        }
        android.os.SystemClock.sleep(450)
        Device.shell("input text 2468")
        Device.shell("input keyevent KEYCODE_ENTER")
    }

    private fun enterDraft(activity: InputFixtureActivity, value: String) = Device.onMain {
        val view = keyboard()
        val hostText = activity.editor.text.toString()
        view.onKeyboardAction(KeyboardAction.LiteralText(value))
        assertEquals(hostText, activity.editor.text.toString())
        assertTrue(labels(view).contains("•".repeat(value.length.coerceAtMost(32))))
        assertFalse(labels(view).contains(value))
    }

    private fun selectPrivatePinyinCandidate(activity: InputFixtureActivity) {
        Device.onMain {
            val view = keyboard()
            val languageKey = views(view).filterIsInstance<TextView>().single {
                it.isShown && it.contentDescription == view.context.getString(UiR.string.key_language)
            }
            if (languageKey.text.toString() == view.context.getString(UiR.string.language_short_english)) {
                languageKey.performClick()
            }
            view.onKeyboardAction(KeyboardAction.Text("n"))
            view.onKeyboardAction(KeyboardAction.Text("i"))
        }
        Device.await { onMain { "你" in labels(keyboard()) } }
        clickText("你")
        Device.onMain {
            assertEquals("", activity.editor.text.toString())
            assertFalse(labels(keyboard()).contains("你"))
            assertTrue(labels(keyboard()).contains("•"))
            keyboard().onKeyboardAction(KeyboardAction.Backspace)
        }
    }

    private fun rejectTruncatedPrivateDraft(activity: InputFixtureActivity) {
        Device.onMain {
            val view = keyboard()
            view.onKeyboardAction(KeyboardAction.LiteralText("a".repeat(SecureClipboardVault.MAX_VALUE_LENGTH)))
            view.onKeyboardAction(KeyboardAction.Text("n"))
            view.onKeyboardAction(KeyboardAction.Text("i"))
        }
        Device.await { onMain { "你" in labels(keyboard()) } }
        clickButton(UiR.string.private_draft_save_close)
        Device.onMain {
            assertTrue(keyboard().isPrivateDraftOpen)
            assertEquals("", activity.editor.text.toString())
        }
        assertEquals(0, graph.secureClipboard.count())
        reopenDraft(activity)
    }

    private fun openShape() {
        clickDescription(UiR.string.shape_open)
    }

    private fun clickDescription(id: Int) = Device.onMain {
        val view = keyboard()
        checkNotNull(views(view).firstOrNull { it.isShown && it.contentDescription == view.context.getString(id) }).performClick()
    }

    private fun clickText(text: String) = Device.onMain {
        checkNotNull(views(keyboard()).filterIsInstance<TextView>().firstOrNull { it.isShown && it.text == text }).performClick()
    }

    private fun clickButton(id: Int) = clickText(Device.context.getString(id))

    private fun awaitButton(id: Int) = Device.await {
        onMain { currentKeyboard()?.let { labels(it).contains(Device.context.getString(id)) } == true }
    }

    private fun keyboard() = checkNotNull(currentKeyboard())

    private fun currentKeyboard() = WindowInspector.getGlobalWindowViews().flatMap(::views)
        .filterIsInstance<ZeroInputView>().firstOrNull { it.isShown }

    private fun choice(value: String) = views(keyboard()).firstOrNull {
        it.isShown && it.contentDescription?.toString()?.substringBefore(' ') == value
    }

    private fun labels(view: View) = views(view).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup) {
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) }
    } else emptyList()

    private fun <T> onMain(action: () -> T): T {
        var value: Result<T>? = null
        Device.onMain { value = runCatching(action) }
        return checkNotNull(value).getOrThrow()
    }

    private fun grant() = AuthenticationGrant.afterSuccessfulSystemAuthentication()
}
