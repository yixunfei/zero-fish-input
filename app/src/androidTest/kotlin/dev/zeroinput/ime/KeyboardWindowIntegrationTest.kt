package dev.zeroinput.ime

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.KeyboardLayoutHost
import dev.zeroinput.ime.ui.KeyboardPlacementMode
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class KeyboardWindowIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun toolbarHideControlDismissesImeAndKeepsTheActiveComposition() =
        withHiddenPrefix(chinese = true, first = "n") { activity ->
            reopenAndEdit(activity, "n")
            await { button("你") != null }
            onMain { requireNotNull(button("你")).performClick() }
            await { activity.editor.text.toString() == "你" &&
                BaseInputConnection.getComposingSpanStart(activity.editor.text) == -1 }
        }

    @Test fun reopenedEnglishWordTakesOneSpaceWithoutRepeatingItsPrefix() =
        withHiddenPrefix(chinese = false, first = "h") { activity ->
            reopenAndEdit(activity, "h")
            onMain { requireNotNull(host()).keyboard.onKeyboardAction(KeyboardAction.Space) }
            await { activity.editor.text.toString() == "hi " &&
                BaseInputConnection.getComposingSpanStart(activity.editor.text) == -1 }
        }

    @Test fun movingTheCursorWhileHiddenRetiresTheOldComposition() =
        withHiddenPrefix(chinese = true, first = "n") { activity ->
            onMain { activity.editor.setSelection(0) }
            reopen(activity)
            await { BaseInputConnection.getComposingSpanStart(activity.editor.text) == -1 }
            onMain { requireNotNull(button("i")).performClick() }
            checkPreedit(activity, "in", end = 1)
        }

    private fun button(label: String) = views(requireNotNull(host()).keyboard)
        .filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == label }

    private fun checkPreedit(activity: InputFixtureActivity, expected: String, end: Int = expected.length) {
        await { activity.editor.text.toString() == expected }
        onMain {
            assertEquals(0, BaseInputConnection.getComposingSpanStart(activity.editor.text))
            assertEquals(end, BaseInputConnection.getComposingSpanEnd(activity.editor.text))
        }
    }

    private fun reopen(activity: InputFixtureActivity) {
        onMain { activity.editor.post {
            activity.getSystemService(InputMethodManager::class.java).showSoftInput(activity.editor, 0)
        } }
        await { host() != null }
    }

    private fun reopenAndEdit(activity: InputFixtureActivity, first: String) {
        reopen(activity)
        checkPreedit(activity, first)
        onMain {
            assertTrue("The hidden composition remains visible after reopening", views(requireNotNull(host()).keyboard)
                .any { it.isShown && it.contentDescription == first })
            requireNotNull(button("i")).performClick()
        }
        checkPreedit(activity, first + "i")
        onMain { requireNotNull(host()).keyboard.onKeyboardAction(KeyboardAction.Backspace) }
        checkPreedit(activity, first)
        onMain { requireNotNull(button("i")).performClick() }
        checkPreedit(activity, first + "i")
    }

    private fun withHiddenPrefix(chinese: Boolean, first: String, action: (InputFixtureActivity) -> Unit) {
        val original = shell("settings get secure default_input_method").trim()
        val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
        val language = settings.lastLanguage
        val pack = settings.lastLanguagePackKey
        var activity: InputFixtureActivity? = null
        try {
            onMain { settings.lastLanguagePackKey = null }
            val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
            shell("ime enable $method"); shell("ime set $method")
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            await(activity.initialKeyboardReady { host() != null })
            val label = activity.getString(if (chinese) UiR.string.language_short_chinese else UiR.string.language_short_english)
            onMain {
                if (button(label) == null) requireNotNull(host()).keyboard.onKeyboardAction(KeyboardAction.SwitchLanguage)
            }
            await { button(label) != null }
            onMain { requireNotNull(button(first)).performClick() }
            checkPreedit(activity, first)
            onMain {
                val keyboard = requireNotNull(host()).keyboard
                views(keyboard).first {
                    it.isShown && it.contentDescription == keyboard.context.getString(UiR.string.keyboard_hide)
                }.performClick()
            }
            await { host() == null }
            checkPreedit(activity, first)
            action(activity)
        } finally {
            activity?.let { onMain { it.finish() } }
            onMain { settings.selectLanguage(language, pack) }
            if (original.isNotBlank() && original != "null") shell("ime set $original")
        }
    }

    @Test fun floatingWindowPassesOutsideTouchesAndAllModesRemainUsable() {
        val original = shell("settings get secure default_input_method").trim()
        val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
        val portrait = settings.keyboardPlacement(false)
        val landscape = settings.keyboardPlacement(true)
        val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
        var activity: InputFixtureActivity? = null
        try {
            shell("ime enable $method"); shell("ime set $method")
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            await(activity.initialKeyboardReady { host() != null })
            onMain { requireNotNull(host()).selectMode(KeyboardPlacementMode.FLOATING) }
            await { host()?.let { it.height > it.inputBounds().height() + 100 } == true }
            var touches = 0
            val point = IntArray(2)
            onMain {
                val view = requireNotNull(host())
                val bounds = view.inputBounds()
                assertTrue(bounds.left >= 0 && bounds.top >= 0 && bounds.right <= view.width && bounds.bottom <= view.height)
                val insets = WindowInsetsCompat.toWindowInsetsCompat(requireNotNull(activity.window.decorView.rootWindowInsets))
                val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                assertTrue("Floating IME must not reserve its full-screen host", imeBottom < view.height)
                activity.editor.setOnTouchListener { _, event -> if (event.actionMasked == MotionEvent.ACTION_DOWN) touches++; false }
                val hostOrigin = IntArray(2).also(view::getLocationOnScreen)
                bounds.offset(hostOrigin[0], hostOrigin[1])
                val editorBounds = android.graphics.Rect()
                assertTrue(activity.editor.getGlobalVisibleRect(editorBounds))
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                editorBounds.left += bars.left + 24
                editorBounds.top += bars.top + 24
                editorBounds.right -= bars.right + 24
                editorBounds.bottom -= bars.bottom + 24
                val outside = listOf(
                    editorBounds.centerX() to editorBounds.top + editorBounds.height() / 4,
                    editorBounds.left to editorBounds.top,
                    editorBounds.right to editorBounds.top,
                    editorBounds.left to editorBounds.bottom,
                ).firstOrNull { (x, y) -> !bounds.contains(x, y) }
                assertNotNull("The fixture needs an editor point outside the floating keyboard", outside)
                point[0] = requireNotNull(outside).first
                point[1] = outside.second
            }
            tap(point[0].toFloat(), point[1].toFloat())
            await { touches > 0 }
            for (mode in listOf(KeyboardPlacementMode.LEFT_HAND, KeyboardPlacementMode.RIGHT_HAND, KeyboardPlacementMode.DOCKED)) {
                onMain { requireNotNull(host()).selectMode(mode) }
                await { host()?.placement?.mode == mode }
                instrumentation.waitForIdleSync()
                onMain {
                    val view = requireNotNull(host())
                    assertTrue(view.height < activity.window.decorView.height)
                    assertTrue(view.inputBounds().right <= view.width)
                    // The IME navigation bar can be taller than the editor's
                    // gesture bar. Validate against the window hosting the panel.
                    val hostBars = WindowInsetsCompat.toWindowInsetsCompat(requireNotNull(view.rootWindowInsets))
                        .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    assertEquals("Docked and one-hand panels must reserve the IME bottom inset exactly once",
                        hostBars.bottom, view.height - view.inputBounds().bottom)
                    val key = views(view).filterIsInstance<android.widget.TextView>().first { it.text.toString() == "q" && it.isShown }
                    key.performClick()
                }
                await { activity.editor.text.isNotEmpty() }
                onMain { activity.editor.setText("") }
            }
        } finally {
            onMain { settings.saveKeyboardPlacement(false, portrait); settings.saveKeyboardPlacement(true, landscape) }
            activity?.let { onMain { it.finish() } }
            if (original.isNotBlank() && original != "null") shell("ime set $original")
        }
    }

    private fun host(): KeyboardLayoutHost? = WindowInspector.getGlobalWindowViews().flatMap(::views)
        .filterIsInstance<KeyboardLayoutHost>().firstOrNull { it.isShown }

    @Test fun orientationSpecificPlacementSurvivesRotationAndRecreation() {
        val original = shell("settings get secure default_input_method").trim()
        val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
        val portrait = settings.keyboardPlacement(false)
        val landscape = settings.keyboardPlacement(true)
        val automation = instrumentation.uiAutomation
        var activity: InputFixtureActivity? = null
        try {
            automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0)
            onMain {
                settings.saveKeyboardPlacement(false, portrait.copy(mode = KeyboardPlacementMode.FLOATING,
                    horizontalPosition = 0.2f, verticalPosition = 0.3f, floatingWidth = 0.8f, oneHandWidth = 0.65f, heightScale = 1f))
                settings.saveKeyboardPlacement(true, landscape.copy(mode = KeyboardPlacementMode.RIGHT_HAND,
                    oneHandWidth = 0.7f, floatingWidth = 0.6f, heightScale = 1.2f))
            }
            val method = "dev.zeroinput.ime.debug/dev.zeroinput.ime.ZeroInputService"
            shell("ime enable $method"); shell("ime set $method")
            activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as InputFixtureActivity
            val bound = activity.initialKeyboardReady { host() != null }
            await { bound() && host()?.placement?.mode == KeyboardPlacementMode.FLOATING }
            fun enlarge() {
                val host = requireNotNull(host())
                val label = host.context.getString(dev.zeroinput.ime.ui.R.string.keyboard_resize)
                val resize = views(host).single { it.isShown && it.contentDescription == label }
                assertTrue(resize.performAccessibilityAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD.id, null))
            }
            onMain { enlarge() }
            automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_90)
            await { host()?.let { it.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
                it.placement.mode == KeyboardPlacementMode.RIGHT_HAND } == true }
            onMain {
                assertEquals(0.7f, requireNotNull(host()).placement.oneHandWidth, 0.001f)
                enlarge()
            }
            automation.setRotation(android.app.UiAutomation.ROTATION_FREEZE_0)
            await { host()?.let { it.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT &&
                it.placement.mode == KeyboardPlacementMode.FLOATING } == true }
            onMain {
                val placement = requireNotNull(host()).placement
                assertEquals(0.2f, placement.horizontalPosition, 0.001f)
                assertEquals(0.3f, placement.verticalPosition, 0.001f)
                assertEquals(0.85f, placement.floatingWidth, 0.001f)
                assertEquals(1.05f, placement.heightScale, 0.001f)
                assertEquals(0.65f, placement.oneHandWidth, 0.001f)
                val reopened = dev.zeroinput.ime.settings.SettingsRepository(instrumentation.targetContext)
                assertEquals(placement, reopened.keyboardPlacement(false))
                val rotated = reopened.keyboardPlacement(true)
                assertEquals(KeyboardPlacementMode.RIGHT_HAND, rotated.mode)
                assertEquals(0.75f, rotated.oneHandWidth, 0.001f)
                assertEquals(0.6f, rotated.floatingWidth, 0.001f)
                assertEquals(1.2f, rotated.heightScale, 0.001f)
            }
        } finally {
            automation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE)
            onMain { settings.saveKeyboardPlacement(false, portrait); settings.saveKeyboardPlacement(true, landscape) }
            activity?.let { onMain { it.finish() } }
            if (original.isNotBlank() && original != "null") shell("ime set $original")
        }
    }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun tap(x: Float, y: Float) {
        instrumentation.waitForIdleSync()
        shell("input tap ${x.toInt()} ${y.toInt()}")
        instrumentation.waitForIdleSync()
    }
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(50)
        }
        fail("Public IME window fixture did not reach expected state")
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
