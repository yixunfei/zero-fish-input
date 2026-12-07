package dev.zeroinput.ime

import android.content.ComponentName
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.settings.MainActivity
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class KeyboardActivationStatusTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun settingsReflectsSystemKeyboardChangesWhileItRemainsOpen() {
        val ownMethod = ComponentName(context, ZeroInputService::class.java).flattenToShortString()
        val original = checkNotNull(currentMethod())
        assertNotEquals("Start the test with the system keyboard selected", ownMethod, original)
        val wasEnabled = shell("ime list -s").lineSequence().any { it.trim() == ownMethod }

        try {
            shell("ime disable $ownMethod")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertVisible(scenario, R.string.setting_disabled)
                assertHomeAction(scenario, R.string.home_keyboard_enable)

                shell("ime enable $ownMethod")
                assertTrue(shell("ime list -s").lineSequence().any { it.trim() == ownMethod })
                assertVisible(scenario, R.string.setting_not_selected)
                assertHomeAction(scenario, R.string.home_keyboard_switch)
                scenario.onActivity { activity -> click(activity.window.decorView, activity.getString(R.string.home_keyboard_switch)) }
                instrumentation.uiAutomation.waitForIdle(150, 3_000)
                shell("input keyevent KEYCODE_BACK")
                assertHomeAction(scenario, R.string.home_keyboard_switch)

                shell("ime set $ownMethod")
                assertEquals(ownMethod, currentMethod())
                assertVisible(scenario, R.string.setting_current)
                assertHomeAction(scenario, R.string.home_keyboard_practice)

                shell("ime set $original")
                assertEquals(original, currentMethod())
                assertVisible(scenario, R.string.setting_not_selected)
                assertHomeAction(scenario, R.string.home_keyboard_switch)
            }
        } finally {
            shell("ime set $original")
            shell("ime ${if (wasEnabled) "enable" else "disable"} $ownMethod")
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun practiceCommitsChineseAndEnglishWithoutSavingTheDraft() {
        val ownMethod = ComponentName(context, ZeroInputService::class.java).flattenToShortString()
        val previousMethod = checkNotNull(currentMethod())
        val wasEnabled = shell("ime list -s").lineSequence().any { it.trim() == ownMethod }
        val settings = (context.applicationContext as ZeroInputApplication).graph.settings
        val previousLanguage = settings.lastLanguage
        val previousPack = settings.lastLanguagePackKey
        try {
            settings.selectBuiltInLanguage(dev.zeroinput.engine.api.InputLanguage.CHINESE)
            shell("ime enable $ownMethod")
            shell("ime set $ownMethod")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertHomeAction(scenario, R.string.home_keyboard_practice)
                openPractice(scenario)
                ensureKeyboardLanguage("中")
                pressLetters("nihao")
                pressKeyboard("你好")
                assertVisible(scenario, R.string.keyboard_practice_success, "你好")
                scenario.onActivity { activity -> click(activity.window.decorView, activity.getString(R.string.keyboard_practice_done)) }
                assertHomeAction(scenario, R.string.home_keyboard_practice)
                openPractice(scenario)
                ensureKeyboardLanguage("En")
                pressLetters("hello")
                pressKeyboardDescription(UiR.string.key_space)
                assertVisible(scenario, R.string.keyboard_practice_success, "hello")
                ensureKeyboardLanguage("中")
                scenario.recreate()
                assertHomeAction(scenario, R.string.home_keyboard_practice)
                openPractice(scenario)
            }
        } finally {
            settings.selectLanguage(previousLanguage, previousPack)
            shell("ime set $previousMethod")
            if (!wasEnabled && previousMethod != ownMethod) shell("ime disable $ownMethod")
        }
    }

    private fun currentMethod(): String? =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)

    private fun assertVisible(scenario: ActivityScenario<MainActivity>, expected: Int, vararg arguments: String) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            var displayed = false
            scenario.onActivity { activity ->
                displayed = findText(activity.window.decorView, activity.getString(expected, *arguments)) != null
            }
            if (displayed) return
            SystemClock.sleep(50)
        }
        fail("Open settings did not show ${context.getString(expected)}")
    }

    private fun assertHomeAction(scenario: ActivityScenario<MainActivity>, expected: Int) {
        assertVisible(scenario, expected)
        scenario.onActivity { activity ->
            val actions = listOf(R.string.home_keyboard_enable, R.string.home_keyboard_switch, R.string.home_keyboard_practice)
            val views = descendants(activity.window.decorView).toList()
            assertEquals(1, actions.count { findText(activity.window.decorView, activity.getString(it)) != null })
            assertFalse(views.filterIsInstance<EditText>().any { it.isShown })
        }
    }

    private fun openPractice(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { activity ->
            click(activity.window.decorView, activity.getString(R.string.home_keyboard_practice))
            val field = descendants(activity.window.decorView).filterIsInstance<EditText>().single { it.isShown }
            assertTrue(field.text.isNullOrEmpty())
            assertTrue(field.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
            assertFalse(field.isSaveEnabled)
        }
    }

    private fun ensureKeyboardLanguage(label: String) {
        val button = keyboardView { it.contentDescription == it.context.getString(UiR.string.key_language) } as TextView
        instrumentation.runOnMainSync { if (button.text.toString() != label) button.performClick() }
        keyboardView { it is TextView && it.contentDescription == it.context.getString(UiR.string.key_language) &&
            it.text.toString() == label }
    }

    private fun pressLetters(letters: String) {
        letters.forEach { pressKeyboard(it.toString()) }
    }

    private fun pressKeyboard(label: String) {
        val key = keyboardView { it is TextView && it.text.toString() == label && it.isClickable }
        instrumentation.runOnMainSync { assertTrue(key.performClick()) }
    }

    private fun pressKeyboardDescription(label: Int) {
        val key = keyboardView { it.contentDescription == it.context.getString(label) }
        instrumentation.runOnMainSync { assertTrue(key.performClick()) }
    }

    private fun keyboardView(matches: (View) -> Boolean): View {
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < deadline) {
            var view: View? = null
            instrumentation.runOnMainSync {
                view = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<ZeroInputView>().filter { it.isShown }.flatMap(::descendants)
                    .firstOrNull { it.isShown && matches(it) }
            }
            view?.let { return it }
            SystemClock.sleep(50)
        }
        throw AssertionError("Practice keyboard control did not appear")
    }

    private fun click(root: View, label: String) = assertTrue(checkNotNull(findText(root, label)).performClick())

    private fun findText(view: View, expected: String): TextView? =
        descendants(view).filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == expected }

    private fun descendants(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) repeat(root.childCount) { yieldAll(descendants(root.getChildAt(it))) }
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
}
