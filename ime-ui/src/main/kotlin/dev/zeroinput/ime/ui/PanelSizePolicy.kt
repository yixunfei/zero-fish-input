package dev.zeroinput.ime.ui

internal enum class PanelExpansion { COMPACT, EXPANDED, FULLSCREEN }

/** Pixel budgets from the current parent constraints, never the previous window size. */
internal object PanelSizePolicy {
    // The default shape result includes a character, its reading and vertical padding.
    const val LOOKUP_ROW_DP = 80

    /** Inline lookup controls share the result row. Leave at least half a tiny window for typing. */
    fun lookupHeight(body: Int, keyboard: Int, resultRow: Int): Int =
        maxOf(body - keyboard, minOf(resultRow, body / 2))

    fun bodyHeight(expansion: PanelExpansion, available: Int, header: Int, compact: Int, extra: Int = 0): Int {
        val bodyLimit = (available - header).coerceAtLeast(0)
        val desired = when (expansion) {
            PanelExpansion.COMPACT -> compact
            PanelExpansion.EXPANDED -> maxOf(compact + extra, (available * 0.65f).toInt() - header)
            PanelExpansion.FULLSCREEN -> bodyLimit
        }
        return desired.coerceIn(0, bodyLimit)
    }
}

internal data class WorkPanelSize(
    val detail: Int,
    val minimumDetail: Int,
    val draft: Int,
    val row: Int,
    val keyboard: Int,
) {
    private val input = draft + row

    fun preferredHeight(split: Boolean): Int = if (split) maxOf(detail, input + keyboard) else detail + input + keyboard

    fun fit(body: Int, split: Boolean): WorkPanelHeights {
        val detailFloor = if (split) 0 else minOf(minimumDetail, body / 2)
        val typing = body - detailFloor
        // First give up the extra draft height. When the window is exceptionally
        // short, keep space for both the input area and the key rows.
        val inputFloor = minOf(row * 2, typing / 2, input)
        val inputHeight = (typing - keyboard).coerceIn(inputFloor, input)
        val keyHeight = minOf(keyboard, typing - inputHeight)
        val detailHeight = if (split) body else body - keyHeight - inputHeight
        return WorkPanelHeights(detailHeight, inputHeight, keyHeight)
    }
}

internal data class WorkPanelHeights(val detail: Int, val input: Int, val keys: Int)
