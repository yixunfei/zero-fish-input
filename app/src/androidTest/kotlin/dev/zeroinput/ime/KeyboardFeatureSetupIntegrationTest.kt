package dev.zeroinput.ime

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.view.inspector.WindowInspector
import android.widget.CompoundButton
import android.widget.TextView
import androidx.core.view.allViews
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.zeroinput.ime.FeatureSetupPrompts.Target
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.dictionaries.DictionaryManagerActivity
import dev.zeroinput.ime.localmodel.LocalModelSettingsActivity
import dev.zeroinput.ime.settings.MainActivity
import dev.zeroinput.ime.testing.DeviceTouch
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.languagepack.PublicResourceCatalog
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the actual IME binding without enabling a feature, granting permission or downloading a resource. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class KeyboardFeatureSetupIntegrationTest {
    private val graph get() = (Device.context.applicationContext as ZeroInputApplication).graph

    @Test fun disabledAiStaysClosedUntilConfirmationOpensOnlyItsSettings() = withEditor { editor ->
        requireDisabledAi()
        DeviceTouch.tap { requireNotNull(button(UiR.string.ai_entry_disabled)).also { assertTrue(it.alpha < 1f) } }
        respond(editor, Target.AI, confirm = false)
        Device.onMain {
            assertFalse(requireNotNull(keyboard()).isAiOpen)
            assertSame(editor, resumed())
        }
        DeviceTouch.tap { requireNotNull(button(UiR.string.ai_entry_disabled)) }
        respond(editor, Target.AI, confirm = true)
        awaitMain("AI settings did not open at the master switch") {
            val destination = resumed() as? MainActivity ?: return@awaitMain false
            destination.window.decorView.findViewsByTextId(R.string.ai_enabled)
                .filterIsInstance<CompoundButton>().any { !it.isChecked && it.getGlobalVisibleRect(Rect()) }
        }
        assertFalse(graph.aiConfigurationSnapshot()?.enabled == true)
    }

    @Test fun changingToPasswordInputRevokesTheOldSetupConfirmation() = withEditor { editor ->
        requireDisabledAi()
        DeviceTouch.tap { requireNotNull(button(UiR.string.ai_entry_disabled)) }
        awaitMain("AI setup prompt was not attached") { prompt(Target.AI) != null }
        lateinit var stale: View
        Device.onMain {
            stale = requireNotNull(prompt(Target.AI)).findViewById(android.R.id.button1)
            editor.editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            editor.getSystemService(InputMethodManager::class.java).restartInput(editor.editor)
        }
        awaitMain("The password editor retained an ordinary setup action") {
            keyboard() != null && button(UiR.string.ai_entry_unavailable) != null && prompt(Target.AI) == null
        }
        Device.onMain {
            stale.performClick()
            assertNull(button(UiR.string.ai_entry_disabled))
            assertNull(button(UiR.string.dictation_hold))
            assertFalse(requireNotNull(keyboard()).isAiOpen)
        }
        Device.instrumentation.waitForIdleSync()
        Device.onMain { assertSame(editor, resumed()) }
    }

    @Test fun unavailableHandwritingAsksBeforeOpeningTheResourceRow() {
        val id = PublicResourceCatalog.HANDWRITING_ID
        val initial = graph.publicResources.status(id)
        assumeTrue(!initial.available || !initial.enabled)
        withEditor { editor ->
            Device.onMain {
                if (button(UiR.string.handwriting_open) == null) {
                    assertTrue(requireNotNull(button(UiR.string.keyboard_tools)).performClick())
                }
            }
            DeviceTouch.tap { requireNotNull(button(UiR.string.handwriting_open)) }
            if (!BuildConfig.LITE_RESOURCES) {
                awaitMain("Resource management action missing") {
                    button(UiR.string.handwriting_manage_resources_description) != null
                }
                Device.onMain { assertNull(prompt(Target.HANDWRITING)) }
                DeviceTouch.tap { requireNotNull(button(UiR.string.handwriting_manage_resources_description)) }
            }
            respond(editor, Target.HANDWRITING, confirm = true)
            awaitMain("Handwriting resource was not brought into view") {
                val manager = resumed() as? DictionaryManagerActivity ?: return@awaitMain false
                val name = manager.getString(R.string.public_resource_handwriting)
                manager.window.decorView.allViews.filterIsInstance<TextView>()
                    .any { it.text.contains(name) && it.getGlobalVisibleRect(Rect()) }
            }
            assertEquals(initial, graph.publicResources.status(id))
        }
    }

    @Test fun liteHoldWithDictationOffOffersSettingsWithoutStartingCapture() {
        assumeTrue(BuildConfig.LITE_RESOURCES && !graph.settings.localDictationEnabled)
        withEditor { editor ->
            awaitMain("Space key did not offer dictation setup") { button(UiR.string.dictation_hold) != null }
            // Wait for the IME entrance animation before resolving the screen coordinates.
            Device.instrumentation.uiAutomation.waitForIdle(400, 4000)
            val location = IntArray(2)
            Device.onMain {
                assertNull(prompt(Target.DICTATION))
                val space = requireNotNull(button(UiR.string.dictation_hold))
                assertTrue(space.getGlobalVisibleRect(Rect()))
                space.getLocationOnScreen(location)
                location[0] += space.width / 2
                location[1] += space.height / 2
            }
            val down = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    location[0].toFloat(), location[1].toFloat(), 0)
                try { Device.instrumentation.sendPointerSync(event) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN)
            try {
                awaitMain("A held space key must offer setup before release") { prompt(Target.DICTATION) != null }
            } finally { touch(MotionEvent.ACTION_UP) }
            respond(editor, Target.DICTATION, confirm = true)
            awaitMain("Dictation settings did not open") {
                val destination = resumed() as? LocalModelSettingsActivity ?: return@awaitMain false
                destination.window.decorView.findViewsByTextId(R.string.local_model_enable_dictation)
                    .filterIsInstance<CompoundButton>().any { !it.isChecked && it.isShown }
            }
            assertFalse(graph.settings.localDictationEnabled)
        }
    }

    private fun requireDisabledAi() {
        Device.await("AI configuration did not load") { graph.aiConfigurationSnapshot() != null }
        assumeTrue(graph.aiConfigurationSnapshot()?.enabled == false)
        awaitMain("Disabled AI shortcut was not shown") { button(UiR.string.ai_entry_disabled) != null }
    }

    private fun respond(editor: InputFixtureActivity, target: Target, confirm: Boolean) {
        awaitMain("Setup confirmation did not appear") { prompt(target) != null }
        Device.onMain {
            assertSame(editor, resumed())
            assertTrue(editor.editor.text.isEmpty())
            assertFalse(requireNotNull(keyboard()).isAiOpen)
        }
        DeviceTouch.tapVisible {
            requireNotNull(prompt(target)).findViewById(if (confirm) android.R.id.button1 else android.R.id.button2)
        }
        awaitMain("Setup confirmation was not dismissed") { prompt(target) == null }
    }

    private fun prompt(target: Target): View? = WindowInspector.getGlobalWindowViews().firstOrNull {
        it.isShown && it.findViewById<TextView>(android.R.id.message)?.text?.toString() == it.context.getString(target.message)
    }

    private fun button(label: Int) = keyboard()?.let { view ->
        view.descendants.firstOrNull { it.isShown && it.contentDescription == view.context.getString(label) }
    }

    private fun keyboard() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
        .filterIsInstance<ZeroInputView>().firstOrNull { it.isShown }

    private fun resumed() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).singleOrNull()

    private fun View.findViewsByTextId(label: Int) = allViews.filterIsInstance<TextView>()
        .filter { it.text.toString() == context.getString(label) }

    private fun awaitMain(message: String, condition: () -> Boolean) = Device.await(message) {
        var ready = false
        Device.onMain { ready = condition() }
        ready
    }

    private fun withEditor(run: (InputFixtureActivity) -> Unit) {
        assumeTrue(!graph.settings.privateDraftEnabled && !graph.settings.incognitoMode && graph.settings.learningEnabled)
        val method = "${Device.context.packageName}/dev.zeroinput.ime.ZeroInputService"
        val previous = Device.shell("settings get secure default_input_method").trim()
        val enabled = Device.shell("ime list -s").lineSequence().any { it.trim() == method }
        var fixture: InputFixtureActivity? = null
        try {
            if (!enabled) Device.shell("ime enable $method")
            if (previous != method) Device.shell("ime set $method")
            val editor = Device.instrumentation.startActivitySync(Intent(Device.context, InputFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("ordinary_fixture", true)) as InputFixtureActivity
            fixture = editor
            Device.showFixtureKeyboard(editor)
            Device.instrumentation.waitForIdleSync()
            run(editor)
            Device.onMain {
                assertTrue(editor.editor.text.isEmpty())
                assertTrue(editor.editorActions.isEmpty())
            }
        } finally {
            Device.onMain {
                val destination = resumed()
                if (destination is MainActivity || destination is LocalModelSettingsActivity ||
                    destination is DictionaryManagerActivity) destination.finish()
                fixture?.finish()
            }
            if (previous != method && previous.isNotBlank() && previous != "null") Device.shell("ime set $previous")
            if (!enabled) Device.shell("ime disable $method")
        }
    }
}
