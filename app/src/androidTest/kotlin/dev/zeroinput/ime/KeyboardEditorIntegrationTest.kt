package dev.zeroinput.ime

import android.content.Intent
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.CompositionSelection
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class KeyboardEditorIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun movingBetweenWordAndSentenceEndAppliesOnlyTheCurrentEnglishHint() {
        val original = shell("settings get secure default_input_method").trim()
        val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
        var activity: InputFixtureActivity? = null
        var switched = false
        try {
            shell("ime enable $method")
            shell("ime set $method")
            val fixture = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("ordinary_fixture", true)
                .putExtra("input_type", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            ) as InputFixtureActivity
            activity = fixture
            awaitInitialKey(fixture, UiR.string.key_language)
            onMain {
                val language = checkNotNull(findKey(UiR.string.key_language)) as TextView
                if (language.text.toString() != "En") switched = language.performClick()
            }
            await { (findKey(UiR.string.key_language) as? TextView)?.text.toString() == "En" }
            fun hasLetter(letter: String) = views(panel()).any {
                it.isShown && it is TextView && it.text.toString() == letter
            }
            onMain {
                fixture.editor.setText("Word. ")
                fixture.editor.setSelection(2)
            }
            await { hasLetter("q") }
            onMain { fixture.editor.setSelection(6) }
            await { hasLetter("Q") }
            onMain { fixture.editor.setSelection(3) }
            await { hasLetter("q") }
            onMain { fixture.editor.setSelection(6) }
            await { hasLetter("Q") }
            onMain {
                // Delayed reports from another editor must not change the next key's case.
                val service = panel().imeService()
                service.onUpdateSelection(40, 40, 41, 43, -1, -1)
                assertTrue(hasLetter("Q"))
                service.onUpdateSelection(43, 43, 44, 44, -1, -1)
                assertTrue(hasLetter("Q"))
                key(panel(), "Q").performClick()
            }
            await { fixture.editor.text.toString() == "Word. Q" && hasLetter("q") }
        } finally {
            onMain {
                if (switched) findKey(UiR.string.key_language)?.performClick()
                activity?.finish()
            }
            if (original.isNotBlank() && original != "null") shell("ime set $original")
        }
    }

    @Test fun symbolPagePeriodFollowsTheEnglishWordWithoutInsertingASpace() {
        val original = shell("settings get secure default_input_method").trim()
        val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
        var activity: InputFixtureActivity? = null
        var switched = false
        try {
            shell("ime enable $method")
            shell("ime set $method")
            val fixture = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            activity = fixture
            awaitInitialKey(fixture, UiR.string.key_language)
            onMain {
                val language = checkNotNull(findKey(UiR.string.key_language)) as TextView
                if (language.text.toString() != "En") switched = language.performClick()
            }
            await { (findKey(UiR.string.key_language) as? TextView)?.text.toString() == "En" }
            onMain { for (letter in "hello") key(panel(), letter.toString()).performClick() }
            await { fixture.editor.text.toString() == "hello" }
            onMain { checkNotNull(findKey(UiR.string.key_symbols)).performClick() }
            await { findKey(UiR.string.key_previous_symbols) != null }
            onMain { key(panel(), ".").performClick() }
            await { fixture.editor.text.endsWith(".") }
            onMain {
                assertEquals("hello.", fixture.editor.text.toString())
                assertEquals(6, fixture.editor.selectionStart)
            }
        } finally {
            onMain {
                if (switched) findKey(UiR.string.key_language)?.performClick()
                activity?.finish()
            }
            if (original.isNotBlank() && original != "null") shell("ime set $original")
        }
    }

    @Test fun pairedSymbolsPutTheNextEditInsideAndTheSettingCanDisablePairing() {
        val original = shell("settings get secure default_input_method").trim()
        val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
        val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
        val originalPairing = settings.pairedSymbolsEnabled
        var activity: InputFixtureActivity? = null
        try {
            onMain { settings.pairedSymbolsEnabled = true }
            shell("ime enable $method")
            shell("ime set $method")
            val fixture = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            activity = fixture
            awaitInitialKey(fixture, UiR.string.key_symbols)
            onMain { checkNotNull(findKey(UiR.string.key_symbols)).performClick() }
            await { findKey(UiR.string.key_previous_symbols) != null }

            onMain { key(panel(), "{").performClick() }
            await { fixture.editor.text.toString() == "{}" && fixture.editor.selectionStart == 1 && fixture.editor.selectionEnd == 1 }
            onMain { key(panel(), "（").performClick() }
            await { fixture.editor.text.toString() == "{（）}" && fixture.editor.selectionStart == 2 }
            onMain { key(panel(), "[").performClick() }
            await { fixture.editor.text.toString() == "{（[]）}" && fixture.editor.selectionStart == 3 }
            onMain { key(panel(), "%").performClick() }
            await { fixture.editor.text.toString() == "{（[%]）}" }

            onMain { settings.pairedSymbolsEnabled = false }
            instrumentation.waitForIdleSync()
            onMain { key(panel(), "(").performClick() }
            await { fixture.editor.text.toString() == "{（[%(]）}" && fixture.editor.selectionStart == 5 }
        } finally {
            onMain {
                activity?.finish()
                settings.pairedSymbolsEnabled = originalPairing
            }
            if (original.isNotBlank() && original != "null") shell("ime set $original")
        }
    }

    @Test fun textEditorRestartAfterEachDigitKeepsManualNumericPage() {
        val original = shell("settings get secure default_input_method").trim()
        val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
        var activity: InputFixtureActivity? = null
        try {
            shell("ime enable $method")
            shell("ime set $method")
            val fixture = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            activity = fixture
            awaitInitialKey(fixture, UiR.string.key_numbers)
            onMain { checkNotNull(findKey(UiR.string.key_numbers)).performClick() }
            for ((index, digit) in "1234567890".withIndex()) {
                onMain { key(panel(), digit.toString()).performClick() }
                await { fixture.editor.text.toString() == "1234567890".take(index + 1) }
                onMain { fixture.getSystemService(InputMethodManager::class.java).restartInput(fixture.editor) }
                // restartInput crosses the system process; main-thread idleness
                // alone can precede delivery of the replacement connection.
                SystemClock.sleep(300)
                instrumentation.waitForIdleSync()
                await { findKey(UiR.string.key_letters) != null }
            }
            onMain { checkNotNull(findKey(UiR.string.key_backspace)).performClick() }
            await { fixture.editor.text.toString() == "123456789" }
            onMain {
                checkNotNull(findKey(UiR.string.key_space)).performClick()
                key(panel(), "0").performClick()
            }
            await { fixture.editor.text.toString() == "123456789 0" }
            onMain { checkNotNull(findKey(UiR.string.key_letters)).performClick() }
            await { findKey(UiR.string.key_shift) != null }
        } finally {
            activity?.let { onMain { it.finish() } }
            if (original.isNotBlank() && original != "null") shell("ime set $original")
        }
    }

    @Test fun pinyinCursorEditsCommitExactlyOnceToTheSameEditor() {
        val original = shell("settings get secure default_input_method").trim()
        val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
        var activity: InputFixtureActivity? = null
        try {
            shell("ime enable $method")
            shell("ime set $method")
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            awaitInitialKey(activity, UiR.string.key_shift) {
                views(panel()).any { it.isShown && it is TextView && it.text.toString() == "c" }
            }
            onMain {
                val language = checkNotNull(findKey(UiR.string.key_language)) as TextView
                if (language.text.toString() == "En") language.performClick()
            }
            await { (findKey(UiR.string.key_language) as? TextView)?.text.toString() == "中" }
            onMain { for (letter in "chaxun") key(panel(), letter.toString()).performClick() }
            await { views(panel()).any { it.isShown && it.contentDescription == it.context.getString(UiR.string.pinyin_separator) } }
            onMain {
                val composition = views(panel()).filterIsInstance<TextView>().single { it.javaClass.simpleName == "CompositionEditorView" }
                assertTrue(composition.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION,
                    android.os.Bundle().apply {
                        putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 1)
                        putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 3)
                    }))
                key(panel(), "e").performClick()
                assertEditedPinyin(panel(), composition)
                checkNotNull(findKey(UiR.string.key_enter)).performClick()
            }
            await { activity.editor.text.toString() == "cexun" }
            onMain { assertEquals(5, activity.editor.selectionStart); assertEquals(5, activity.editor.selectionEnd) }
        } finally {
            activity?.let { onMain { it.finish() } }
            if (original.isNotBlank() && original != "null") shell("ime set $original")
        }
    }

    private fun assertEditedPinyin(panel: ZeroInputView, composition: TextView) {
        // Candidate-dependent syllable spaces belong to the display only.
        assertEquals("cexun", composition.text.toString().replace(" ", ""))
        val original = panel.onCompositionSelection
        val selections = mutableListOf<Pair<CompositionSelection, String>>()
        try {
            panel.onCompositionSelection = { range, raw -> selections += range to raw }
            assertTrue(composition.performClick())
            assertEquals(CompositionSelection(2) to "cexun", selections.single())
        } finally {
            panel.onCompositionSelection = original
        }
    }

    @Test fun numericInputAndEditorActionFollowRestartedEditorConfiguration() {
        val original = shell("settings get secure default_input_method").trim()
        val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
        var activity: InputFixtureActivity? = null
        try {
            shell("ime enable $method")
            shell("ime set $method")
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("input_type", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL)
                .putExtra("ime_options", EditorInfo.IME_ACTION_DONE)) as InputFixtureActivity
            awaitInitialKey(activity, UiR.string.key_done)
            onMain { for (label in listOf("-", "1", ".", "2")) key(panel(), label).performClick() }
            await { activity.editor.text.toString() == "-1.2" }
            onMain { checkNotNull(findKey(UiR.string.key_done)).performClick() }
            await { activity.editorActions.contains(EditorInfo.IME_ACTION_DONE) }
            onMain {
                activity.editor.setText("")
                activity.editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                activity.editor.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_ENTER_ACTION or
                    EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                activity.getSystemService(InputMethodManager::class.java).restartInput(activity.editor)
            }
            await { findKey(UiR.string.key_enter) != null && views(panel()).any { it is TextView && it.text.toString() == "q" } }
            onMain { checkNotNull(findKey(UiR.string.key_enter)).performClick() }
            await { activity.editor.text.toString() == "\n" }
            onMain { assertFalse(activity.editorActions.contains(EditorInfo.IME_ACTION_SEARCH)) }
        } finally {
            activity?.let { onMain { it.finish() } }
            if (original.isNotBlank() && original != "null") shell("ime set $original")
        }
    }

    @Test fun timedShiftHoldLocksCaseAndCancelledHoldDoesNotLock() {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        val actions = mutableListOf<KeyboardAction>()
        try {
            instrumentation.waitForIdleSync()
            val shift = onMainValue { key(activity.keyboard, activity.getString(UiR.string.key_shift)) }
            onMain {
                activity.keyboard.onKeyboardAction = { actions += it }
                touch(shift, MotionEvent.ACTION_DOWN)
            }
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 150L)
            onMain {
                touch(shift, MotionEvent.ACTION_UP)
                key(activity.keyboard, "Q").performClick()
                key(activity.keyboard, "W").performClick()
                assertEquals(listOf(KeyboardAction.Text("Q"), KeyboardAction.Text("W")), actions)
                // Shift also changes Chinese punctuation, which can replace the key row.
                assertTrue(key(activity.keyboard, activity.getString(UiR.string.key_shift)).performClick())
            }
            instrumentation.waitForIdleSync()
            onMain {
                val current = key(activity.keyboard, activity.getString(UiR.string.key_shift))
                assertTrue(current.isEnabled && current.width > 0)
                touch(current, MotionEvent.ACTION_DOWN)
                assertTrue(current.isPressed)
                touch(current, MotionEvent.ACTION_CANCEL)
                assertTrue(!current.isPressed)
            }
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 150L)
            onMain { assertNotNull(key(activity.keyboard, "q")) }
        } finally { onMain { activity.finish() } }
    }

    private fun awaitInitialKey(activity: InputFixtureActivity, label: Int, ready: () -> Boolean = { true }) {
        val bound = activity.initialKeyboardReady { panelOrNull() != null }
        await { bound() && findKey(label) != null && ready() }
    }

    private fun panelOrNull() = WindowInspector.getGlobalWindowViews().flatMap(::views).filterIsInstance<ZeroInputView>().firstOrNull { it.isShown }
    private fun panel() = checkNotNull(panelOrNull())
    private fun findKey(label: Int): View? = WindowInspector.getGlobalWindowViews().flatMap(::views)
        .filterIsInstance<ZeroInputView>().filter { it.isShown }.flatMap(::views)
        .firstOrNull { it.isShown && it.contentDescription?.toString() == it.context.getString(label) }
    private fun key(root: View, label: String) = views(root).first {
        it.isShown && (it.contentDescription?.toString() == label || it is TextView && it.text.toString() == label) }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun touch(view: View, action: Int) {
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, view.width / 2f, view.height / 2f, 0).also { view.dispatchTouchEvent(it); it.recycle() }
    }
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMainValue(condition)) return
            SystemClock.sleep(50)
        }
        fail("Public editor fixture did not reach the expected state")
    }
    private fun onMain(action: () -> Unit) { onMainValue(action) }
    private fun <T> onMainValue(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }
    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().use { reader -> reader.readText() }
    }
}
