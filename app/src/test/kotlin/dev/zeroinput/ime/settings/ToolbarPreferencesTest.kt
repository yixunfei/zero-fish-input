package dev.zeroinput.ime.settings

import android.app.Application
import android.content.Context
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.KeyboardTheme
import dev.zeroinput.ime.ui.ToolbarAction
import dev.zeroinput.ime.ui.ToolbarLayout
import dev.zeroinput.ime.ui.ToolbarSpacing
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class ToolbarPreferencesTest {
    private val prefs = RuntimeEnvironment.getApplication()
        .getSharedPreferences("toolbar-settings", Context.MODE_PRIVATE)

    @Test fun explicitOrderAndEmptyHiddenSetSurviveThemeChangesAndReopening() {
        val order = ToolbarAction.entries.reversed()
        val toolbar = ToolbarLayout(order, emptySet(), ToolbarSpacing.RELAXED)
        for (theme in KeyboardTheme.entries) {
            val selected = KeyboardStylePresets.apply(KeyboardAppearance(toolbar = toolbar), theme)
            AppearancePreferences(prefs).write(selected)
            assertEquals(toolbar, AppearancePreferences(prefs).read().toolbar)
        }
        AppearancePreferences(prefs).write(KeyboardAppearance())
        assertEquals(ToolbarLayout(), AppearancePreferences(prefs).read().toolbar)
    }

    @Test fun missingOversizedAndUnknownValuesKeepTheDefaultAndProtectMore() {
        prefs.edit().clear().putString("keyboard.theme", "MINT").commit()
        assertEquals(KeyboardAppearance(theme = KeyboardTheme.MINT), AppearancePreferences(prefs).read())
        prefs.edit().putString("keyboard.toolbar.order", "EMOJI,".repeat(200))
            .putString("keyboard.toolbar.spacing", "unknown")
            .putBoolean("keyboard.toolbar.hidden", true).commit()
        assertEquals(ToolbarLayout(), AppearancePreferences(prefs).read().toolbar)
        prefs.edit().putString("keyboard.toolbar.order", "EMOJI,EMOJI,SHAPE")
            .putString("keyboard.toolbar.hidden", "MORE,VAULT").commit()
        val value = AppearancePreferences(prefs).read().toolbar
        assertEquals(listOf(ToolbarAction.EMOJI) + (ToolbarAction.entries - ToolbarAction.EMOJI), value.order)
        assertEquals(setOf(ToolbarAction.VAULT), value.hidden)
    }
}
