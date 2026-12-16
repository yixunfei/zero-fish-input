package dev.zeroinput.ime

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.*
import dev.zeroinput.ime.ui.R as UiR
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class GlideEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun allFiveGlideLayoutsDecodeAndCommitThroughTheRealEditor() = verifyLayouts(dense = false)

    @Test fun denseGlidesStillDecodeAndCommitAfterThePointLimit() = verifyLayouts(dense = true)

    @SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledLiftCannotChooseAGlideWord() = checkInterruptedTap(close = false)

    @SdkSuppress(minSdkVersion = 33)
    @Test fun cancelledLiftCannotDismissGlideChoices() = checkInterruptedTap(close = true)

    @androidx.annotation.RequiresApi(33)
    private fun checkInterruptedTap(close: Boolean) =
        withLayouts(listOf(GlideLayout.ENGLISH_QWERTY)) { activity, _ ->
            val label = if (close) activity.getString(UiR.string.glide_cancel)
                else activity.getString(UiR.string.glide_choose, "hello")
            fun target() = visibleText().firstOrNull { it.contentDescription == label && it.width > 0 }
            onMain { views(checkNotNull(panel())).filterIsInstance<KeyboardPanel>().single().traceGlide("hello") }
            await { target() != null && visibleText().any { it.text.toString() == "hello" } }
            val keyboard = onMain { checkNotNull(panel()) }
            val host = onMain { generateSequence<View>(keyboard) { it.parent as? View }
                .filterIsInstance<KeyboardLayoutHost>().first() }
            val button = onMain { checkNotNull(target()) }
            for (root in listOf(host, keyboard, button)) {
                onMain { root.dispatchTestTap(button, cancelled = true) }
                instrumentation.waitForIdleSync()
                onMain {
                    assertTrue("Cancelled tap inserted a word", activity.editor.text.isEmpty())
                    assertSame("Cancelled tap dismissed the choices", button, target())
                }
            }
            onMain { host.dispatchTestTap(button, cancelled = false) }
            await { target() == null && activity.editor.text.toString() == if (close) "" else "hello " }
        }

    @Test fun shiftAndCapsLockPreviewTheSpellingCommittedByTheChosenGlide() =
        withLayouts(listOf(GlideLayout.ENGLISH_QWERTY)) { activity, _ ->
            fun shiftKey() = visibleText().single { it.contentDescription == it.context.getString(UiR.string.key_shift) }
            fun chooseWord(word: String, prefix: String) {
                onMain { views(checkNotNull(panel())).filterIsInstance<KeyboardPanel>().single().traceGlide("HELLO") }
                await { visibleText().any { it.text.toString().equals("hello", ignoreCase = true) } }
                onMain {
                    val choice = visibleText().first { it.text.toString().equals("hello", ignoreCase = true) }
                    assertEquals(word, choice.text.toString())
                    assertEquals(choice.context.getString(UiR.string.glide_choose, word), choice.contentDescription)
                    assertEquals(prefix, activity.editor.text.toString())
                    assertTrue(choice.performClick())
                }
                await { activity.editor.text.toString() == "$prefix$word " }
            }
            onMain { assertTrue(shiftKey().performClick()) }
            chooseWord("Hello", "")
            onMain { assertTrue(shiftKey().performLongClick()) }
            chooseWord("HELLO", "Hello ")
        }

    @Test fun pendingInputCancellationStopsAChosenWord() = checkCancelledChoice { it.cancelPendingInputEvents() }

    @Test fun losingAndRegainingFocusCannotResumeAChosenWord() = checkCancelledChoice {
        it.dispatchWindowFocusChanged(false)
        it.dispatchWindowFocusChanged(true)
    }

    private fun checkCancelledChoice(cancel: (ZeroInputView) -> Unit) =
        withLayouts(listOf(GlideLayout.ENGLISH_QWERTY)) { activity, _ ->
            fun glide() {
                onMain { views(checkNotNull(panel())).filterIsInstance<KeyboardPanel>().single().traceGlide("hello") }
                await { visibleText().any { it.text.toString() == "hello" } }
            }
            fun choose() = assertTrue(visibleText().first { it.text.toString() == "hello" }.performClick())
            glide()
            onMain {
                choose()
                // The choice has posted the first slice, but no letter has been sent yet.
                cancel(checkNotNull(panel()))
            }
            instrumentation.waitForIdleSync()
            onMain { assertTrue("A cancelled glide reached the editor", activity.editor.text.isEmpty()) }
            glide()
            onMain { choose() }
            await { activity.editor.text.toString() == "hello " }
        }

    private fun verifyLayouts(dense: Boolean) = withLayouts(GlideLayout.entries) { activity, layout ->
        val code = when (layout) {
            GlideLayout.ENGLISH_QWERTY -> "hello"
            GlideLayout.PINYIN_QWERTY -> "nihao"
            GlideLayout.PINYIN_NINE_KEY -> "64426"
            else -> "nihk"
        }
        onMain {
            val keyboard = views(requireNotNull(panel())).filterIsInstance<KeyboardPanel>().single()
            if (dense) keyboard.traceGlide(code, stepsPerKey = 128, interval = 4L)
            else keyboard.traceGlide(code)
        }
        await {
            visibleText().any { it.text.toString() == "hello" || it.text.toString().contains("ni hao") }
        }
        onMain { visibleText().first { it.text.toString() == "hello" || it.text.toString().contains("ni hao") }.performClick() }
        if (layout == GlideLayout.ENGLISH_QWERTY) await { activity.editor.text.toString() == "hello " }
        else {
            await { visibleText().any { it.text.toString() == "你好" } }
            onMain { visibleText().first { it.text.toString() == "你好" }.performClick() }
            await { activity.editor.text.toString() == "你好" }
        }
        onMain {
            activity.editor.setText("")
            activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java).restartInput(activity.editor)
        }
    }

    private fun withLayouts(layouts: List<GlideLayout>, verify: (InputFixtureActivity, GlideLayout) -> Unit) {
        val originalMethod = shell("settings get secure default_input_method").trim()
        val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
        val originalOptions = settings.chineseInputOptions
        val originalEnabled = settings.glideTypingEnabled
        val originalLearning = settings.learningEnabled
        var activity: InputFixtureActivity? = null
        try {
            onMain { settings.glideTypingEnabled = true; settings.learningEnabled = false }
            val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
            shell("ime enable $method"); shell("ime set $method")
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            for (layout in layouts) {
                await { panel() != null }
                onMain {
                    settings.chineseInputOptions = originalOptions.copy(
                        keyboardLayout = if (layout == GlideLayout.PINYIN_NINE_KEY) ChineseKeyboardLayout.NINE_KEY else ChineseKeyboardLayout.FULL,
                        doublePinyinScheme = when (layout) {
                            GlideLayout.DOUBLE_PINYIN_MICROSOFT -> DoublePinyinScheme.MICROSOFT
                            GlideLayout.DOUBLE_PINYIN_ZIRANMA -> DoublePinyinScheme.ZIRANMA
                            else -> DoublePinyinScheme.OFF
                        })
                    val isEnglish = requireNotNull(panel()).availableGlideLayout == GlideLayout.ENGLISH_QWERTY
                    if (isEnglish != (layout == GlideLayout.ENGLISH_QWERTY)) requireNotNull(panel()).onKeyboardAction(KeyboardAction.SwitchLanguage)
                }
                await { panel()?.availableGlideLayout == layout &&
                    (layout == GlideLayout.ENGLISH_QWERTY || panel()?.renderedEngineStatus == InputEngineStatus.READY) }
                verify(activity, layout)
            }
        } finally {
            onMain {
                settings.chineseInputOptions = originalOptions
                settings.glideTypingEnabled = originalEnabled
                settings.learningEnabled = originalLearning
            }
            activity?.let { onMain { it.finish() } }
            if (originalMethod.isNotBlank() && originalMethod != "null") shell("ime set $originalMethod")
        }
    }

    private fun panel() = WindowInspector.getGlobalWindowViews().flatMap(::views).filterIsInstance<ZeroInputView>().firstOrNull { it.isShown }
    private fun visibleText() = panel()?.let(::views).orEmpty().filterIsInstance<TextView>().filter { it.isShown }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 30_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(50)
        }
        fail("Public glide fixture did not reach expected state")
    }
    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return requireNotNull(result).getOrThrow()
    }
    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText() }
    }
}
