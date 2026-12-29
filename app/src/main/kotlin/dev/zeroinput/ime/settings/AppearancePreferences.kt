package dev.zeroinput.ime.settings

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.KeyboardBackground
import dev.zeroinput.ime.ui.KeyboardHeight
import dev.zeroinput.ime.ui.KeyboardMaterial
import dev.zeroinput.ime.ui.KeyboardTheme
import dev.zeroinput.ime.ui.ToolbarAction
import dev.zeroinput.ime.ui.ToolbarLayout
import dev.zeroinput.ime.ui.ToolbarSpacing
import dev.zeroinput.ime.ui.WorkPanelDensity
import dev.zeroinput.ime.ui.ExpandedCandidateAppearance
import dev.zeroinput.ime.ui.ExpandedCandidateDensity
import dev.zeroinput.ime.ui.ExpandedCandidateLayout

/** Nonsensitive appearance identifiers; image bytes never enter preferences. */
internal class AppearancePreferences(private val preferences: SharedPreferences) {
    fun read() = KeyboardAppearance(
        theme = enumValue("theme", KeyboardTheme.CLASSIC),
        height = enumValue("height", KeyboardHeight.STANDARD),
        material = enumValue("material", KeyboardMaterial.FLAT),
        borders = preferences.getBoolean("keyboard.borders", false),
        cornerRadius = number("radius", 8), keySpacing = number("spacing", 2),
        background = enumValue("background", KeyboardBackground.SOLID),
        backgroundColor = if (preferences.contains("keyboard.background-color")) number("background-color", 0) else null,
        backgroundOpacity = number("opacity", 100), backgroundDim = number("dim", 15),
        backgroundBlur = number("blur", 0), imageRevision = preferences.getString("keyboard.image", "").orEmpty(),
        expandedCandidates = ExpandedCandidateAppearance(
            layout = enumValue("candidates.layout", ExpandedCandidateLayout.ADAPTIVE),
            density = enumValue("candidates.density", ExpandedCandidateDensity.SPACIOUS),
            textSize = number("candidates.text-size", 18),
            separators = preferences.getBoolean("keyboard.candidates.separators", true),
        ),
        workPanelDensity = enumValue("work-panel-density", WorkPanelDensity.STANDARD),
        toolbar = readToolbar(),
    ).sanitized()

    fun write(appearance: KeyboardAppearance) {
        val value = appearance.sanitized()
        preferences.edit {
            putString("keyboard.theme", value.theme.name)
            putString("keyboard.height", value.height.name)
            putString("keyboard.material", value.material.name)
            putBoolean("keyboard.borders", value.borders)
            putInt("keyboard.radius", value.cornerRadius)
            putInt("keyboard.spacing", value.keySpacing)
            putString("keyboard.background", value.background.name)
            value.backgroundColor?.let { putInt("keyboard.background-color", it) } ?: remove("keyboard.background-color")
            putInt("keyboard.opacity", value.backgroundOpacity)
            putInt("keyboard.dim", value.backgroundDim)
            putInt("keyboard.blur", value.backgroundBlur)
            putString("keyboard.image", value.imageRevision)
            putString("keyboard.candidates.layout", value.expandedCandidates.layout.name)
            putString("keyboard.candidates.density", value.expandedCandidates.density.name)
            putInt("keyboard.candidates.text-size", value.expandedCandidates.textSize)
            putBoolean("keyboard.candidates.separators", value.expandedCandidates.separators)
            putString("keyboard.work-panel-density", value.workPanelDensity.name)
            putString("keyboard.toolbar.order", value.toolbar.order.joinToString(",") { it.name })
            putString("keyboard.toolbar.hidden", value.toolbar.hidden.sortedBy { it.ordinal }.joinToString(",") { it.name })
            putString("keyboard.toolbar.spacing", value.toolbar.spacing.name)
        }
    }

    private fun readToolbar(): ToolbarLayout {
        val defaults = ToolbarLayout()
        fun stored(key: String) = try {
            preferences.getString("keyboard.toolbar.$key", null)?.takeIf { it.length <= 512 }
        } catch (_: ClassCastException) { null }
        fun actions(key: String): List<ToolbarAction>? {
            val names = stored(key) ?: return null
            if (names.isEmpty()) return emptyList()
            val parts = names.split(',', limit = ToolbarAction.entries.size + 1)
            if (parts.size > ToolbarAction.entries.size) return null
            return parts.map { name -> ToolbarAction.entries.firstOrNull { it.name == name } ?: return null }
        }
        val spacing = stored("spacing")
        return ToolbarLayout(
            order = actions("order") ?: defaults.order,
            hidden = actions("hidden")?.toSet() ?: defaults.hidden,
            spacing = ToolbarSpacing.entries.firstOrNull { it.name == spacing } ?: defaults.spacing,
        )
    }

    private fun number(key: String, default: Int) = preferences.getInt("keyboard.$key", default)
    private inline fun <reified T : Enum<T>> enumValue(key: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == preferences.getString("keyboard.$key", null) } ?: default
}
