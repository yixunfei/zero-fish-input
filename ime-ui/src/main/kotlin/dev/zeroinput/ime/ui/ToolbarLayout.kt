package dev.zeroinput.ime.ui

/** The names of these actions are stored in appearance preferences. */
enum class ToolbarAction(val label: Int) {
    SHAPE(R.string.shape_open),
    STEGO(R.string.stego_open),
    CIPHER(R.string.cipher_open),
    PRIVATE_DRAFT(R.string.private_draft_open),
    VAULT(R.string.secure_clipboard_open),
    AI(R.string.ai_open),
    MORE(R.string.keyboard_tools),
    NUMBERS(R.string.key_numbers),
    EMOJI(R.string.expression_smileys),
    COPY_SELECTION(R.string.secure_clipboard_copy_selection),
    HANDWRITING(R.string.handwriting_open),
    LANGUAGE(R.string.language_switch),
    LAYOUT(R.string.switch_keyboard_layout),
    SCRIPT(R.string.switch_chinese_script),
    FUZZY(R.string.fuzzy_toggle),
    PLACEMENT(R.string.keyboard_placement),
    SETTINGS(R.string.keyboard_settings),
}

enum class ToolbarSpacing(internal val widthDp: Int) {
    COMPACT(48), STANDARD(52), RELAXED(56),
}

/** Hidden shortcuts stay in More. Runtime eligibility always takes precedence over the chosen layout. */
data class ToolbarLayout(
    val order: List<ToolbarAction> = ToolbarAction.entries,
    val hidden: Set<ToolbarAction> = defaultHidden,
    val spacing: ToolbarSpacing = ToolbarSpacing.COMPACT,
) {
    fun sanitized(): ToolbarLayout {
        val actions = ToolbarAction.entries
        val known = order.take(actions.size).distinct()
        return copy(
            order = known + actions.filterNot { it in known },
            hidden = hidden - ToolbarAction.MORE,
        )
    }

    internal val automaticOrder: Boolean get() = order == ToolbarAction.entries && hidden == defaultHidden

    companion object {
        private val defaultHidden = ToolbarAction.entries.dropWhile { it != ToolbarAction.COPY_SELECTION }.toSet()
    }
}

/** Resolve only on a settings change. A compact viewport must not override an explicit order. */
internal class ToolbarOrders(val layout: ToolbarLayout, val aiEnabled: Boolean) {
    val standard = deferDisabledAi(layout.order)
    val compact = if (!layout.automaticOrder) standard else withLeading(listOf(
        ToolbarAction.MORE, ToolbarAction.AI, ToolbarAction.CIPHER, ToolbarAction.PRIVATE_DRAFT, ToolbarAction.VAULT,
    ))
    val expanded = withLeading(if (layout.automaticOrder) {
        listOf(ToolbarAction.COPY_SELECTION, ToolbarAction.AI) + layout.order.dropWhile { it != ToolbarAction.HANDWRITING }
    } else layout.order.filter { it in layout.hidden })

    private fun withLeading(first: List<ToolbarAction>): List<ToolbarAction> =
        deferDisabledAi(first + layout.order.filterNot { it in first })

    private fun deferDisabledAi(order: List<ToolbarAction>): List<ToolbarAction> =
        if (aiEnabled) order else order - ToolbarAction.AI + ToolbarAction.AI
}
