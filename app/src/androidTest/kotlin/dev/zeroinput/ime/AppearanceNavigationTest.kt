package dev.zeroinput.ime

import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import dev.zeroinput.ime.settings.KeyboardAppearanceActivity
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.ToolbarAction
import dev.zeroinput.ime.ui.ToolbarLayout
import dev.zeroinput.ime.ui.ToolbarSpacing
import dev.zeroinput.ime.ui.WorkPanelDensity
import dev.zeroinput.ime.ui.ZeroInputView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import dev.zeroinput.ime.ui.R as UiR

@RunWith(AndroidJUnit4::class)
class AppearanceNavigationTest {
    @Test fun editingTheToolbarUpdatesThePreviewAndResetsOnlyItsOwnOptions() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
        val original = settings.keyboardAppearance
        val latest = KeyboardAppearance(cornerRadius = 17)
        try {
            settings.keyboardAppearance = KeyboardAppearance()
            ActivityScenario.launch(KeyboardAppearanceActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    appearanceButton(activity, R.string.appearance_section_toolbar).performClick()
                    val views = descendants(optionsScroll(activity))
                    fun check(action: ToolbarAction) = views.filterIsInstance<MaterialCheckBox>()
                        .single { it.text == activity.getString(action.label) }
                    assertFalse(check(ToolbarAction.MORE).isEnabled)
                    val handwriting = check(ToolbarAction.HANDWRITING)
                    assertFalse(handwriting.isChecked)
                    // A concurrent appearance edit must survive a click on the already visible controls.
                    settings.keyboardAppearance = latest.copy(
                        toolbar = latest.toolbar.copy(hidden = latest.toolbar.hidden - ToolbarAction.SETTINGS))
                    handwriting.performClick()
                    assertTrue(handwriting.isChecked)
                    assertTrue(check(ToolbarAction.SETTINGS).isChecked)
                    fun arrow(label: Int) = views.single {
                        it.contentDescription == activity.getString(label, handwriting.text)
                    }
                    assertTrue(arrow(R.string.toolbar_move_up).performLongClick())
                    assertFalse(arrow(R.string.toolbar_move_up).isEnabled)
                    arrow(R.string.toolbar_move_down).performClick()
                    assertEquals(ToolbarAction.HANDWRITING, settings.keyboardAppearance.toolbar.order[1])
                    arrow(R.string.toolbar_move_up).performClick()
                    appearanceButton(activity, R.string.toolbar_spacing_relaxed).performClick()
                }
                instrumentation.waitForIdleSync()
                val toolbar = settings.keyboardAppearance.toolbar
                assertEquals(ToolbarAction.HANDWRITING, toolbar.order.first())
                assertFalse(ToolbarAction.HANDWRITING in toolbar.hidden)
                assertEquals(ToolbarSpacing.RELAXED, toolbar.spacing)
                scenario.recreate()
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    assertTrue(appearanceButton(activity, R.string.appearance_section_toolbar).isChecked)
                    assertTrue(appearanceButton(activity, R.string.toolbar_spacing_relaxed).isChecked)
                    val shortcut = descendants(preview(activity)).single {
                        it.isShown && it.contentDescription == activity.getString(UiR.string.handwriting_open)
                    }
                    assertEquals(0, shortcut.left)
                    assertTrue(shortcut.getGlobalVisibleRect(android.graphics.Rect()))
                    assertEquals(latest.copy(toolbar = toolbar), settings.keyboardAppearance)
                    appearanceButton(activity, R.string.toolbar_restore).performClick()
                    assertEquals(latest.copy(toolbar = ToolbarLayout()), settings.keyboardAppearance)
                }
            }
        } finally { settings.keyboardAppearance = original }
    }

    @Test fun reselectingCurrentSectionKeepsKeyboardFocusAndCheckedState() {
        ActivityScenario.launch(KeyboardAppearanceActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val button = descendants(activity.window.decorView).filterIsInstance<MaterialButton>().single {
                    it.text == activity.getString(R.string.appearance_section_style)
                }
                // Establish focus without changing the device-wide touch mode.
                button.isFocusableInTouchMode = true
                assertTrue("Fixture must acquire focus", button.requestFocus())
                button.performClick()
                assertTrue("Reselecting must retain focus", button.hasFocus())
                assertTrue(button.isChecked)
            }
        }
    }

    @Test fun recreationKeepsBackgroundSectionAndItsScrollWithoutChangingAppearance() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
        val original = settings.keyboardAppearance
        ActivityScenario.launch(KeyboardAppearanceActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                descendants(activity.window.decorView).filterIsInstance<MaterialButton>().single {
                    it.text == activity.getString(dev.zeroinput.ime.ui.R.string.appearance_background)
                }.performClick()
            }
            instrumentation.waitForIdleSync()
            var offset = 0
            scenario.onActivity { activity ->
                val scroll = optionsScroll(activity)
                scroll.scrollTo(0, scroll.getChildAt(0).height)
                offset = scroll.scrollY
                assertTrue(offset > 0)
            }
            scenario.recreate()
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                assertEquals(offset, optionsScroll(activity).scrollY)
                assertTrue(descendants(activity.window.decorView).filterIsInstance<MaterialButton>().single {
                    it.text == activity.getString(dev.zeroinput.ime.ui.R.string.appearance_background)
                }.isChecked)
                assertEquals(original, settings.keyboardAppearance)
            }
        }
    }

    @Test fun workPanelDensityUpdatesThePreviewAndSurvivesRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val settings = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph.settings
        val original = settings.keyboardAppearance
        try {
            settings.keyboardAppearance = KeyboardAppearance()
            ActivityScenario.launch(KeyboardAppearanceActivity::class.java).use { scenario ->
                scenario.onActivity { activity -> appearanceButton(activity, UiR.string.work_panel_appearance).performClick() }
                var standardHeight = 0
                scenario.onActivity { activity ->
                    val preview = preview(activity)
                    assertTrue(preview.isPrivateDraftOpen)
                    standardHeight = preview.height
                    val compact = appearanceButton(activity, UiR.string.work_panel_compact)
                    compact.requestRectangleOnScreen(android.graphics.Rect(0, 0, compact.width, compact.height), true)
                    assertTrue(compact.getGlobalVisibleRect(android.graphics.Rect()))
                    compact.performClick()
                    assertEquals(WorkPanelDensity.COMPACT, settings.keyboardAppearance.workPanelDensity)
                }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity -> assertTrue(preview(activity).height < standardHeight) }
                scenario.recreate()
                scenario.onActivity { activity ->
                    assertTrue(appearanceButton(activity, UiR.string.work_panel_appearance).isChecked)
                    assertTrue(appearanceButton(activity, UiR.string.work_panel_compact).isChecked)
                    assertTrue(preview(activity).isPrivateDraftOpen)
                }
            }
        } finally {
            settings.keyboardAppearance = original
        }
    }

    private fun appearanceButton(activity: KeyboardAppearanceActivity, label: Int) =
        descendants(optionsScroll(activity)).filterIsInstance<MaterialButton>().single { it.text == activity.getString(label) }

    private fun preview(activity: KeyboardAppearanceActivity) = descendants(activity.window.decorView)
        .filterIsInstance<ZeroInputView>().single()

    private fun optionsScroll(activity: KeyboardAppearanceActivity) = descendants(activity.window.decorView)
        .filterIsInstance<ScrollView>().single { scroll ->
            descendants(scroll).any { it is dev.zeroinput.ime.settings.AppearanceOptionsView }
        }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
