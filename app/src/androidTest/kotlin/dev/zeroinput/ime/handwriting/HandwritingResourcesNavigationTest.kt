package dev.zeroinput.ime.handwriting

import android.content.ComponentName
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.zeroinput.ime.BuildConfig
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ZeroInputService
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.dictionaries.DictionaryManagerActivity
import dev.zeroinput.ime.testing.DeviceTouch
import dev.zeroinput.ime.testing.InputFixtureActivity
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.languagepack.PublicResourceCatalog
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class HandwritingResourcesNavigationTest {
    @Test fun missingAndDisabledResourcesOpenTheExistingRowAndReturnToTheKeyboard() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("publicHandwritingResource") == "true")
        assertTrue(Device.shell("dumpsys connectivity").contains("Active default network: none"))
        val store = (Device.context.applicationContext as ZeroInputApplication).graph.publicResources
        val id = PublicResourceCatalog.HANDWRITING_ID
        val initial = store.list().single { it.pack.id == id }
        assumeTrue(!initial.downloaded && !initial.bundled && initial.enabled)
        val archive = File(checkNotNull(Device.context.getExternalFilesDir(null)), "product-ux-handwriting.zip")
        assertTrue(archive.isFile)
        val ime = ComponentName(Device.context, ZeroInputService::class.java).flattenToShortString()
        val previous = Device.shell("settings get secure default_input_method").trim()
        val enabled = Device.shell("ime list -s").lineSequence().any { it.trim() == ime }
        try {
            Device.shell("ime enable $ime")
            Device.shell("ime set $ime")
            ActivityScenario.launch(InputFixtureActivity::class.java).use { fixture ->
                openKeyboard(fixture)
                checkManagementRow(R.string.public_resource_missing)
                openKeyboard(fixture)
                store.install(initial.pack, archive)
                checkInstalledHandwriting(fixture)
                store.setEnabled(id, false)
                checkManagementRow(R.string.public_resource_disabled)
                openKeyboard(fixture)
                Device.onMain {
                    val panel = checkNotNull(keyboard())
                    assertFalse(panel.isHandwritingOpen)
                    val key = checkNotNull(descendants(panel).filterIsInstance<TextView>().firstOrNull {
                        it.isShown && it.text.toString() == "a"
                    })
                    assertTrue(key.performClick())
                }
                var input: InputFixtureActivity? = null
                fixture.onActivity { input = it }
                Device.await("Regular typing must resume in the original editor") {
                    var typed = false
                    Device.onMain { typed = input?.editor?.text?.isNotEmpty() == true }
                    typed
                }
            }
        } finally {
            store.remove(id)
            store.setEnabled(id, initial.enabled)
            Device.shell("ime set $previous")
            if (!enabled) Device.shell("ime disable $ime")
        }
    }

    private fun openKeyboard(fixture: ActivityScenario<InputFixtureActivity>) {
        var activity: InputFixtureActivity? = null
        fixture.onActivity { activity = it; it.editor.requestFocus() }
        Device.showFixtureKeyboard(checkNotNull(activity))
    }

    private fun checkInstalledHandwriting(fixture: ActivityScenario<InputFixtureActivity>) {
        pressKeyboardAction(UiR.string.keyboard_tools)
        pressKeyboardAction(UiR.string.handwriting_open)
        var canvas: View? = null
        Device.await("Writing surface did not settle") {
            Device.onMain {
                val panel = checkNotNull(keyboard())
                canvas = descendants(panel).firstOrNull {
                    it.isShown && it.width > 0 && it.height > 0 &&
                        it.contentDescription == panel.context.getString(UiR.string.handwriting_canvas)
                }
            }
            canvas != null
        }
        Device.onMain {
            val surface = checkNotNull(canvas)
            val side = minOf(surface.width, surface.height) * .7f
            fun stroke(dx: Float, dy: Float) {
                val now = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val sign = if (action == MotionEvent.ACTION_DOWN) -1 else 1
                    val event = MotionEvent.obtain(now, now, action,
                        (surface.width + sign * dx * side) / 2, (surface.height + sign * dy * side) / 2, 0)
                    try { assertTrue(surface.dispatchTouchEvent(event)) } finally { event.recycle() }
                }
            }
            stroke(.85f, 0f)
            stroke(0f, 1f)
        }
        val deadline = SystemClock.elapsedRealtime() + 60_000
        var clicked = false
        while (!clicked && SystemClock.elapsedRealtime() < deadline) {
            Device.onMain {
                val panel = checkNotNull(keyboard())
                val label = panel.context.getString(UiR.string.handwriting_candidate_value, "十")
                clicked = descendants(panel).firstOrNull { it.isShown && it.contentDescription == label }?.performClick() == true
            }
            if (!clicked) SystemClock.sleep(40)
        }
        assertTrue("Public handwriting fixture did not produce a selectable character", clicked)
        fun awaitEditor(expected: String) = Device.await("Handwriting editor did not confirm the expected edit") {
            var matches = false
            fixture.onActivity { matches = it.editor.text.toString() == expected }
            matches
        }
        awaitEditor("十")
        Device.onMain {
            val panel = checkNotNull(keyboard())
            assertFalse(panel.containsHandwritingCandidate("十"))
            val surface = checkNotNull(canvas)
            val now = SystemClock.uptimeMillis()
            fun touch(action: Int) {
                val event = MotionEvent.obtain(now, now, action, 32f, 32f, 0)
                try { assertTrue(surface.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN)
            val delete = panel.context.getString(UiR.string.handwriting_delete)
            assertTrue(descendants(panel).first { it.isShown && it.contentDescription == delete }.performClick())
            touch(MotionEvent.ACTION_UP)
        }
        // A subsequent edit confirms that the previous character survived the unfinished stroke.
        pressKeyboardAction(UiR.string.handwriting_space)
        awaitEditor("十 ")
        pressKeyboardAction(UiR.string.handwriting_delete)
        awaitEditor("十")
        pressKeyboardAction(UiR.string.handwriting_delete)
        awaitEditor("")
        Device.onMain { checkNotNull(keyboard()).returnToKeyboard() }
    }

    private fun checkManagementRow(state: Int) {
        pressKeyboardAction(UiR.string.keyboard_tools)
        pressKeyboardAction(UiR.string.handwriting_open)
        if (!BuildConfig.LITE_RESOURCES) pressKeyboardAction(UiR.string.handwriting_manage_resources_description)
        val message = Device.context.getString(R.string.feature_setup_handwriting_message)
        fun prompt() = WindowInspector.getGlobalWindowViews().firstOrNull {
            it.isShown && it.findViewById<TextView>(android.R.id.message)?.text?.toString() == message
        }
        Device.await("Resource navigation must wait for explicit confirmation") {
            var ready = false
            Device.onMain { ready = prompt() != null && keyboard()?.isHandwritingOpen == true }
            ready
        }
        DeviceTouch.tapVisible { checkNotNull(prompt()).findViewById<View>(android.R.id.button1) }
        var anchored = false
        Device.await("Handwriting settings did not scroll to the requested resource") {
            Device.onMain {
                val title = Device.context.getString(R.string.public_resource_handwriting)
                val status = Device.context.getString(state)
                val rows = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                anchored = rows.filterIsInstance<TextView>().any {
                    it.text.contains(title) && it.text.contains(status) &&
                        it.getGlobalVisibleRect(android.graphics.Rect())
                }
            }
            anchored
        }
        Device.onMain {
            val manager = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<DictionaryManagerActivity>().single()
            val back = descendants(manager.window.decorView)
                .firstOrNull { it.isShown && it.contentDescription == manager.getString(R.string.navigate_up) }
            assertTrue(checkNotNull(back).performClick())
            assertTrue(manager.isFinishing)
        }
    }

    private fun pressKeyboardAction(label: Int) {
        var clicked = false
        Device.await("Handwriting action did not appear") {
            if (clicked) return@await true
            Device.onMain {
                val panel = keyboard()
                if (panel != null) {
                    val text = panel.context.getString(label)
                    clicked = descendants(panel).firstOrNull {
                        it.isShown && it.contentDescription == text
                    }?.performClick() == true
                }
            }
            clicked
        }
    }

    private fun keyboard() = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
        .filterIsInstance<ZeroInputView>().firstOrNull { it.isShown }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) repeat(view.childCount) { yieldAll(descendants(view.getChildAt(it))) }
    }
}
